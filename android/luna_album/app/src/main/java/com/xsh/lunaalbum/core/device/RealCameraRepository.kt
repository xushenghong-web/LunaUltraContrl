// Kotlin guideline compliant (android-kotlin-standard)
@file:Suppress("ImportOrdering")

package com.xsh.lunaalbum.core.device
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.media.CameraFile
import com.xsh.lunaalbum.core.media.Ucd2ListParser
import com.xsh.lunaalbum.core.prefs.IdentityStore
import com.xsh.lunaalbum.core.protocol.WifiCredentials
import com.xsh.lunaalbum.core.transport.ble.BleCandidate
import com.xsh.lunaalbum.core.transport.ble.BleException
import com.xsh.lunaalbum.core.transport.ble.BleProvisioner
import com.xsh.lunaalbum.core.transport.ble.ScannerHandle
import com.xsh.lunaalbum.core.transport.tcp.TcpTransport
import com.xsh.lunaalbum.core.util.suspendRunCatching
import com.xsh.lunaalbum.core.wifi.VpnCheck
import com.xsh.lunaalbum.core.wifi.WifiLink
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Real gateway: BLE bootstrap (identity approval + Wi-Fi credentials) → join
 * camera AP → TCP session in the media-library state with auto-reconnect.
 * Covers FR-001..FR-003 and FR-010's reconnect loop; media listing and
 * download are separate Stage 2/4 layers that ride on the session staying
 * open.
 */
class RealCameraRepository(
    private val context: Context,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val identityStore: IdentityStore,
    private val wifiLink: WifiLink,
) : CameraGateway {

    private val provisioner = BleProvisioner(context)

    private val mutablePhase = MutableStateFlow(AppPhase.Idle)
    override val phase: StateFlow<AppPhase> = mutablePhase.asStateFlow()

    private val mutableSteps = MutableStateFlow(ProvisionSteps())
    override val steps: StateFlow<ProvisionSteps> = mutableSteps.asStateFlow()

    private val mutableControl = MutableStateFlow(ControlState())
    override val control: StateFlow<ControlState> = mutableControl.asStateFlow()

    private val mutableNotices = MutableSharedFlow<CameraNotice>(extraBufferCapacity = 16)
    override val notices: SharedFlow<CameraNotice> = mutableNotices

    private val tcp = TcpTransport(HOST, PORT, io)
    private var session: CameraSession? = null
    private var connectJob: Job? = null
    private val stopped = java.util.concurrent.atomic.AtomicBoolean(true)
    private val manualRetry = Channel<Unit>(Channel.CONFLATED)

    override fun connect() {
        if (mutablePhase.value == AppPhase.Provisioning) return
        stopped.set(false)
        mutablePhase.value = AppPhase.Provisioning
        connectJob = scope.launch(io) { runProvisioning() }
    }

    /**
     * FR-010 manual reconnect: wakes the 2-second probe timer immediately and
     * allows one interactive Wi-Fi re-join if the AP association was dropped.
     */
    override fun reconnect() {
        if (mutablePhase.value != AppPhase.Reconnecting) return
        L.i(TAG, "manual reconnect requested")
        manualRetry.trySend(Unit)
    }

    override suspend fun fileList(): Result<List<CameraFile>> {
        val current = session ?: return Result.failure(IllegalStateException("no session"))
        return suspendRunCatching { Ucd2ListParser.parse(current.fileListRaw()) }
    }

    override suspend fun fileThumbnail(uri: String): Result<ByteArray> {
        val current = session ?: return Result.failure(IllegalStateException("no session"))
        return suspendRunCatching { current.fileThumbnailRaw(uri) }
    }

    override fun shutdown() {
        stopped.set(true)
        connectJob?.cancel()
        session?.close()
        provisioner.release()
        wifiLink.release()
        mutablePhase.value = AppPhase.Idle
    }

    // ---- provisioning pipeline (FR-001..FR-003) ------------------------------

    private suspend fun runProvisioning() {
        if (VpnCheck.isVpnActive(context)) {
            fail(FailureKeys.VPN_ACTIVE, VpnActiveException())
            return
        }
        mutableSteps.value = ProvisionSteps(s1 = StepState.Active, connecting = true)
        val startedAtMs = android.os.SystemClock.elapsedRealtime()
        val outcome = suspendRunCatching {
            val candidate = scanForCamera()
            val scanElapsedMs = android.os.SystemClock.elapsedRealtime() - startedAtMs
            L.i(TAG, "BLE scan hit ${candidate.address} in ${scanElapsedMs}ms")
            mutableSteps.value = mutableSteps.value.copy(s1 = StepState.Done, s2 = StepState.Active)
            val device = bluetoothDevice(candidate.address)
            val saved = identityStore.credentials()
            val result = provisioner.provision(
                device = device,
                identity = identityStore.identity,
                onStage = { stage -> onProvisionStage(stage) },
                keepOpen = true, // fw 1.2.7 anchor: BLE link must stay up for the TCP session
                cachedHint = saved?.let {
                    BleProvisioner.CachedHint(WifiCredentials(it.ssid, it.password), it.firmware)
                },
            )
            identityStore.saveBleAddress(candidate.address)
            identityStore.saveCredentials(result.wifi.ssid, result.wifi.password, result.device.firmware)
            mutableSteps.value = mutableSteps.value.copy(s4 = StepState.Done, s5 = StepState.Active)
            wifiLink.connectToCameraAp(result.wifi.ssid, result.wifi.password)
            runSessionLoop()
        }
        outcome.onFailure { error ->
            if (error is CancellationException) throw error
            fail(mapFailureKey(error), error)
        }
    }

    private fun onProvisionStage(stage: BleProvisioner.Stage) {
        when (stage) {
            BleProvisioner.Stage.GREETING, BleProvisioner.Stage.KEY_EXCHANGE ->
                mutableSteps.value = mutableSteps.value.copy(s2 = StepState.Active)
            BleProvisioner.Stage.AWAITING_APPROVAL ->
                mutableSteps.value = mutableSteps.value.copy(s2 = StepState.Done, s3 = StepState.Active)
            BleProvisioner.Stage.WIFI_CREDENTIALS ->
                mutableSteps.value = mutableSteps.value.copy(s3 = StepState.Done, s4 = StepState.Active)
        }
    }

    private suspend fun scanForCamera(): BleCandidate {
        val preferredAddress = identityStore.lastBleAddress()
        val candidates = withTimeout(SCAN_TOTAL_TIMEOUT_MS) {
            suspendCancellableCoroutine<List<BleCandidate>> { continuation ->
                val handle = ScannerHandle(
                    context = context,
                    durationMs = SCAN_DURATION_MS,
                    preferredAddress = preferredAddress,
                ) { found ->
                    if (continuation.isActive) continuation.resume(found)
                }
                continuation.invokeOnCancellation { handle.finish() }
            }
        }
        return candidates.firstOrNull() ?: throw BleException("no BE80 advertiser found")
    }

    /**
     * TCP session + bounded reconnect probe loop (FR-010): on disconnect, clears
     * preview via [AppPhase.Reconnecting] and probes every 2 s up to 30 times.
     * After 30 failed probes, tears down links and returns to ConnectScreen for
     * manual reconnection.
     */
    private suspend fun runSessionLoop() {
        val credentials = identityStore.credentials()
        mutableControl.value = mutableControl.value.copy(firmware = credentials?.firmware.orEmpty())
        val initialConnected = runSingleSession(
            notifyReconnect = false,
            connectTimeoutMs = INITIAL_TCP_TIMEOUT_MS,
        )
        if (stopped.get()) return
        if (!initialConnected) {
            throw BleException("tcp session never connected")
        }
        while (!stopped.get()) {
            if (!awaitReconnectProbe()) return
        }
    }

    /** Runs one TCP session until it ends; returns true if [onConnected] was reached. */
    private suspend fun runSingleSession(
        notifyReconnect: Boolean,
        connectTimeoutMs: Long,
        stabilizeMs: Long = 0L,
    ): Boolean {
        var reachedConnected = false
        val callbacks = sessionCallbacks {
            reachedConnected = true
            if (notifyReconnect) mutableNotices.tryEmit(CameraNotice.Reconnected)
        }
        val sessionOnce = CameraSession(identityStore.identity, tcp, io, callbacks)
        session = sessionOnce
        try {
            val outcome = suspendRunCatching {
                sessionOnce.runOnce(callbacks, connectTimeoutMs, stabilizeMs)
            }
            outcome.onFailure { error ->
                if (error is CancellationException) throw error
                L.w(TAG, "session interrupted: ${error.message}")
            }
        } finally {
            sessionOnce.close()
            if (session === sessionOnce) session = null
        }
        return reachedConnected
    }

    /**
     * Enters [AppPhase.Reconnecting] and probes every [RECONNECT_INTERVAL_MS]
     * up to [RECONNECT_MAX_ATTEMPTS] times. Returns true if a session recovered
     * (and subsequently ended, needing a fresh budget) or false on timeout/stop.
     */
    private suspend fun awaitReconnectProbe(): Boolean {
        mutablePhase.value = AppPhase.Reconnecting
        mutableControl.value = mutableControl.value.copy(
            offline = true,
            reconnectAttempt = 0,
            reconnectMax = RECONNECT_MAX_ATTEMPTS,
        )
        val tracker = ReconnectTracker(
            apSearchSinceUs = android.os.SystemClock.elapsedRealtimeNanos() / NANOS_PER_MICRO + AP_RESCAN_GUARD_US,
        )
        var recovered = false
        var attempt = 1
        while (attempt <= RECONNECT_MAX_ATTEMPTS && !stopped.get() && !recovered) {
            val manual = withTimeoutOrNull(RECONNECT_INTERVAL_MS) { manualRetry.receive() } != null
            if (!stopped.get()) {
                mutableControl.value = mutableControl.value.copy(
                    offline = true,
                    reconnectAttempt = attempt,
                    reconnectMax = RECONNECT_MAX_ATTEMPTS,
                )
                L.i(TAG, "reconnect probe $attempt/$RECONNECT_MAX_ATTEMPTS (manual=$manual)")
                recovered = !VpnCheck.isVpnActive(context) &&
                    prepareProbeNetwork(attempt, manual, tracker) &&
                    runSingleSession(
                        notifyReconnect = true,
                        connectTimeoutMs = RECONNECT_TCP_TIMEOUT_MS,
                        stabilizeMs = RECONNECT_STABILITY_MS,
                    )
            }
            attempt += 1
        }
        if (!recovered && !stopped.get()) returnToManualConnect()
        return recovered
    }

    private suspend fun prepareProbeNetwork(
        attempt: Int,
        manual: Boolean,
        tracker: ReconnectTracker,
    ): Boolean {
        val saved = identityStore.credentials() ?: return false
        val alreadyOnAp = wifiLink.bindExistingCameraNetwork(saved.ssid) || wifiLink.hasBoundNetwork()
        return if (alreadyOnAp) {
            ensureBleAnchor()
            true
        } else {
            tryAutoRejoinCameraAp(saved.ssid, saved.password, attempt, manual, tracker)
        }
    }

    private suspend fun tryAutoRejoinCameraAp(
        ssid: String,
        password: String,
        attempt: Int,
        manual: Boolean,
        tracker: ReconnectTracker,
    ): Boolean {
        if (attempt in SCAN_ATTEMPTS) {
            val started = wifiLink.requestScan()
            L.i(TAG, "reconnect Wi-Fi scan attempt=$attempt started=$started")
        }
        val apBack = wifiLink.isCameraApVisibleSince(ssid, tracker.apSearchSinceUs)
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val cooldownOk = manual || (nowMs - tracker.lastRejoinAtMs >= AUTO_REJOIN_COOLDOWN_MS)
        if ((!manual && !apBack) || !cooldownOk) return false

        tracker.lastRejoinAtMs = nowMs
        L.i(TAG, "camera AP $ssid ready (manual=$manual, apBack=$apBack), rejoining")
        ensureBleAnchor()
        wifiLink.release()
        val timeout = if (manual) MANUAL_REJOIN_TIMEOUT_MS else AUTO_REJOIN_TIMEOUT_MS
        return suspendRunCatching {
            wifiLink.connectToCameraAp(ssid, password, timeout)
        }.onFailure { error ->
            if (error is CancellationException) throw error
            L.w(TAG, "camera AP rejoin failed: ${error.message}")
        }.isSuccess
    }

    private suspend fun ensureBleAnchor() {
        if (provisioner.isAnchorConnected()) return
        val address = identityStore.lastBleAddress() ?: return
        L.i(TAG, "BLE anchor disconnected, reconnecting GATT to $address")
        suspendRunCatching { provisioner.reconnectAnchor(bluetoothDevice(address)) }
            .onFailure { error ->
                if (error is CancellationException) throw error
                L.w(TAG, "BLE anchor reconnect failed: ${error.message}")
            }
    }

    private fun returnToManualConnect() {
        L.w(TAG, "reconnect timed out after $RECONNECT_MAX_ATTEMPTS attempts; returning to connect screen")
        session?.close()
        session = null
        provisioner.release()
        wifiLink.release()
        mutableControl.value = ControlState()
        mutableSteps.value = ProvisionSteps(connecting = false, errorKey = FailureKeys.RECONNECT_TIMEOUT)
        mutablePhase.value = AppPhase.Failed
    }

    private fun sessionCallbacks(onSessionReady: () -> Unit = {}) = CameraSession.Callbacks(
        onConnected = { info ->
            mutablePhase.value = AppPhase.Connected
            mutableControl.value = mutableControl.value.copy(
                firmware = info.firmware,
                offline = false,
                reconnectAttempt = 0,
                reconnectMax = 0,
            )
            mutableSteps.value = mutableSteps.value.copy(
                s5 = StepState.Done, connecting = false, errorKey = null,
            )
            onSessionReady()
            L.i(TAG, "connected: ${info.model} fw ${info.firmware}")
        },
    )

    // ---- helpers --------------------------------------------------------------

    private fun fail(key: String, error: Throwable) {
        L.w(TAG, "provisioning failed ($key): ${error.message}")
        mutableSteps.value = mutableSteps.value.copy(connecting = false, errorKey = key)
        mutablePhase.value = AppPhase.Failed
        provisioner.release()
        wifiLink.release()
    }

    private fun mapFailureKey(error: Throwable): String = when {
        error is VpnActiveException -> FailureKeys.VPN_ACTIVE
        error is SecurityException -> FailureKeys.PERMISSION
        error is WifiLink.WifiJoinException -> FailureKeys.WIFI_CONNECT
        "no BE80 advertiser" in (error.message ?: "") -> FailureKeys.BLE_SCAN
        "scheme 3" in (error.message ?: "") -> FailureKeys.KEY_EXCHANGE
        "authorization failed" in (error.message ?: "") -> FailureKeys.AUTH_REJECTED
        "Wi-Fi credentials" in (error.message ?: "") -> FailureKeys.NO_CREDENTIALS
        "Unexpected model" in (error.message ?: "") -> FailureKeys.BLE_GATT
        "tcp session never connected" in (error.message ?: "") -> FailureKeys.TCP_CONNECT
        error is BleException -> FailureKeys.BLE_GATT
        else -> FailureKeys.TCP_CONNECT
    }

    @SuppressLint("MissingPermission") // permission flow is owned by the caller (FR-001)
    private fun bluetoothDevice(address: String) =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager)
            .adapter.getRemoteDevice(address)

    private class VpnActiveException : IllegalStateException("VPN is active")

    private class ReconnectTracker(
        val apSearchSinceUs: Long,
        var lastRejoinAtMs: Long = -AUTO_REJOIN_COOLDOWN_MS,
    )

    private companion object {
        const val TAG = "CameraRepo"
        const val HOST = "192.168.42.1"
        const val PORT = 6666
        const val SCAN_DURATION_MS = 20_000L
        const val SCAN_TOTAL_TIMEOUT_MS = 25_000L
        const val INITIAL_TCP_TIMEOUT_MS = 6_000L
        const val RECONNECT_TCP_TIMEOUT_MS = 2_000L
        const val RECONNECT_STABILITY_MS = 3_500L
        const val MANUAL_REJOIN_TIMEOUT_MS = 15_000L
        const val AUTO_REJOIN_TIMEOUT_MS = 8_000L
        const val AUTO_REJOIN_COOLDOWN_MS = 10_000L
        const val RECONNECT_INTERVAL_MS = 2_000L
        const val RECONNECT_MAX_ATTEMPTS = 30
        const val NANOS_PER_MICRO = 1_000L
        const val AP_RESCAN_GUARD_US = 4_000_000L
        val SCAN_ATTEMPTS = setOf(3, 9, 16, 23)
    }
}
