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
import com.xsh.lunaalbum.core.transport.ble.BleCandidate
import com.xsh.lunaalbum.core.transport.ble.BleException
import com.xsh.lunaalbum.core.transport.ble.BleProvisioner
import com.xsh.lunaalbum.core.transport.ble.ScannerHandle
import com.xsh.lunaalbum.core.transport.tcp.TcpTransport
import com.xsh.lunaalbum.core.util.suspendRunCatching
import com.xsh.lunaalbum.core.wifi.WifiLink
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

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

    override fun connect() {
        if (mutablePhase.value == AppPhase.Provisioning) return
        stopped.set(false)
        mutablePhase.value = AppPhase.Provisioning
        connectJob = scope.launch(io) { runProvisioning() }
    }

    /**
     * FR-010 manual reconnect: the auto-reconnect loop is already tight (each
     * pass re-joins Wi-Fi and retries the session), so the manual button only
     * matters as an immediate re-join trigger — release and re-join the AP now
     * instead of waiting for the current pass to wind down.
     */
    override fun reconnect() {
        if (mutablePhase.value != AppPhase.Reconnecting) return
        scope.launch(io) {
            L.i(TAG, "manual reconnect requested")
            wifiLink.release()
            val saved = identityStore.credentials() ?: return@launch
            suspendRunCatching { wifiLink.connectToCameraAp(saved.ssid, saved.password) }
                .onFailure { L.w(TAG, "manual wifi rejoin failed: ${it.message}") }
        }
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
        mutableSteps.value = ProvisionSteps(s1 = StepState.Active, connecting = true)
        val startedAtMs = android.os.SystemClock.elapsedRealtime()
        val outcome = suspendRunCatching {
            val candidate = scanForCamera()
            val scanElapsedMs = android.os.SystemClock.elapsedRealtime() - startedAtMs
            L.i(TAG, "BLE scan hit ${candidate.address} in ${scanElapsedMs}ms")
            mutableSteps.value = mutableSteps.value.copy(s1 = StepState.Done, s2 = StepState.Active)
            val device = bluetoothDevice(candidate.address)
            val result = provisioner.provision(
                device,
                identityStore.identity,
                onStage = { stage -> onProvisionStage(stage) },
                keepOpen = true, // fw 1.2.7 anchor: BLE link must stay up for the TCP session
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

    /** TCP session + reconnect loop (FR-010); runs until [shutdown] or failure. */
    private suspend fun runSessionLoop() {
        val credentials = identityStore.credentials()
        mutableControl.value = mutableControl.value.copy(firmware = credentials?.firmware.orEmpty())
        while (!stopped.get()) {
            val callbacks = sessionCallbacks()
            val sessionOnce = CameraSession(identityStore.identity, tcp, io, callbacks)
            session = sessionOnce
            val outcome = suspendRunCatching { sessionOnce.runOnce(callbacks) }
            outcome.onFailure { error ->
                if (error is CancellationException) throw error
                L.w(TAG, "session interrupted: ${error.message}")
            }
            if (stopped.get()) return
            if (!wasEverConnected()) {
                throw BleException("tcp session never connected")
            }
            mutablePhase.value = AppPhase.Reconnecting
            mutableControl.value = mutableControl.value.copy(offline = true)
            wifiLink.release()
            suspendRunCatching {
                val saved = identityStore.credentials()
                if (saved != null) wifiLink.connectToCameraAp(saved.ssid, saved.password)
            }.onFailure { L.w(TAG, "wifi rejoin failed: ${it.message}") }
        }
    }

    private fun wasEverConnected(): Boolean = mutableSteps.value.s5 == StepState.Done

    private fun sessionCallbacks() = CameraSession.Callbacks(
        onConnected = { info ->
            mutablePhase.value = AppPhase.Connected
            mutableControl.value = mutableControl.value.copy(
                firmware = info.firmware, offline = false,
            )
            mutableSteps.value = mutableSteps.value.copy(
                s5 = StepState.Done, connecting = false, errorKey = null,
            )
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

    private companion object {
        const val TAG = "CameraRepo"
        const val HOST = "192.168.42.1"
        const val PORT = 6666
        const val SCAN_DURATION_MS = 20_000L
        const val SCAN_TOTAL_TIMEOUT_MS = 25_000L
    }
}
