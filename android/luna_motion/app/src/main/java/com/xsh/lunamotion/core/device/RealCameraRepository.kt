// Kotlin guideline compliant (android-kotlin-standard)
@file:Suppress("ImportOrdering")

package com.xsh.lunamotion.core.device
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import com.xsh.lunamotion.core.log.L
import com.xsh.lunamotion.core.prefs.IdentityStore
import com.xsh.lunamotion.core.protocol.GimbalAngle
import com.xsh.lunamotion.core.transport.ble.BleCandidate
import com.xsh.lunamotion.core.transport.ble.BleException
import com.xsh.lunamotion.core.transport.ble.BleProvisioner
import com.xsh.lunamotion.core.transport.ble.ScannerHandle
import com.xsh.lunamotion.core.transport.tcp.TcpTransport
import com.xsh.lunamotion.core.wifi.WifiLink
import com.xsh.lunamotion.feature.motion.MotionEngine
import com.xsh.lunamotion.feature.motion.MotionStreamer
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
 * camera AP → TCP session with auto-reconnect. Covers FR-001..FR-008, FR-013.
 * The motion engine (feature/motion) drives [setAngle] at 30 Hz once installed
 * by the container.
 */
class RealCameraRepository(
    private val context: Context,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val identityStore: IdentityStore,
    private val wifiLink: WifiLink,
) : CameraGateway, MotionLink {

    private val provisioner = BleProvisioner(context)

    private val mutablePhase = MutableStateFlow(AppPhase.Idle)
    override val phase: StateFlow<AppPhase> = mutablePhase.asStateFlow()

    private val mutableSteps = MutableStateFlow(ProvisionSteps())
    override val steps: StateFlow<ProvisionSteps> = mutableSteps.asStateFlow()

    private val mutableControl = MutableStateFlow(ControlState())
    override val control: StateFlow<ControlState> = mutableControl.asStateFlow()

    private val mutableTarget = MutableStateFlow(GimbalTarget(0f, 0f))
    override val target: StateFlow<GimbalTarget> = mutableTarget.asStateFlow()

    private val mutableNotices = MutableSharedFlow<CameraNotice>(extraBufferCapacity = 16)
    override val notices: SharedFlow<CameraNotice> = mutableNotices

    private val tcp = TcpTransport(HOST, PORT, io)
    private var session: CameraSession? = null
    private var connectJob: Job? = null
    private val stopped = java.util.concurrent.atomic.AtomicBoolean(true)

    /** MotionStreamer installed by the container once constructed. */
    var motionStreamer: MotionStreamer? = null

    override fun connect() {
        if (mutablePhase.value == AppPhase.Provisioning) return
        stopped.set(false)
        mutablePhase.value = AppPhase.Provisioning
        // Pre-warm the IMU (bias window ~2-3 s) NOW: BLE provisioning takes
        // 20-40 s, so by the time TCP is up the source is ready — no dead
        // yaw for the first seconds after connecting.
        motionStreamer?.warmUpSources()
        connectJob = scope.launch(io) { runProvisioning() }
    }

    override fun photo() {
        scope.launch(io) {
            runCatching { session?.photo() }
                .onSuccess { mutableNotices.emit(CameraNotice.PhotoTaken) }
                .onFailure { L.w(TAG, "photo failed: ${it.message}") }
        }
    }

    override fun recordToggle() {
        scope.launch(io) {
            val recording = mutableControl.value.recording
            runCatching {
                if (recording) session?.recordStop() else session?.recordStart()
            }.onSuccess {
                mutableNotices.emit(if (recording) CameraNotice.RecordStopped else CameraNotice.RecordStarted)
            }.onFailure { L.w(TAG, "record toggle failed: ${it.message}") }
        }
    }

    override fun recenter() {
        scope.launch(io) { doRecenter() }
    }

    override fun recalibrate() {
        scope.launch(io) { doRecalibrate() }
    }

    override fun startMotion() {
        motionStreamer?.start()
    }

    override fun stopMotion() {
        motionStreamer?.stop()
    }

    override fun shutdown() {
        stopped.set(true)
        connectJob?.cancel()
        motionStreamer?.stop()
        session?.close()
        wifiLink.release()
        mutablePhase.value = AppPhase.Idle
    }

    // ---- MotionLink ---------------------------------------------------------

    override fun setAngle(pitch: Float, yaw: Float) {
        session?.setAngle(pitch, yaw)
        // UI shows the command RELATIVE to the home pose (recenter/rebind
        // sets home), per the user contract: recenter reads 0/0, right-turn
        // yaw positive, top-edge-down pitch negative.
        val homeYaw = motionStreamer?.homeYawDeg ?: 0.0
        val homePitch = motionStreamer?.homePitchDeg ?: 0.0
        val relYaw = MotionEngine.wrap180(yaw.toDouble() - homeYaw)
        val relPitch = MotionEngine.wrap180(pitch.toDouble() - homePitch)
        mutableTarget.value = GimbalTarget(relYaw.toFloat(), relPitch.toFloat())
        motionStreamer?.activeSourceLabel?.let { label ->
            if (mutableControl.value.sourceLabel != label) {
                mutableControl.value = mutableControl.value.copy(sourceLabel = label)
            }
        }
    }

    override suspend fun getAngle(): GimbalAngle? = session?.getAngle()

    override suspend fun sendRecenter() = session?.recenter() ?: Unit

    // ---- provisioning pipeline (FR-001..FR-003) ------------------------------

    private suspend fun runProvisioning() {
        mutableSteps.value = ProvisionSteps(s1 = StepState.Active, connecting = true)
        val outcome = runCatching {
            val candidate = scanForCamera()
            mutableSteps.value = mutableSteps.value.copy(s1 = StepState.Done, s2 = StepState.Active)
            val device = bluetoothDevice(candidate.address)
            val result = provisioner.provision(device, identityStore.identity) { stage -> onProvisionStage(stage) }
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
        val candidates = withTimeout(SCAN_TOTAL_TIMEOUT_MS) {
            suspendCancellableCoroutine<List<BleCandidate>> { continuation ->
                val handle = ScannerHandle(context, SCAN_DURATION_MS) { found ->
                    if (continuation.isActive) continuation.resume(found)
                }
                continuation.invokeOnCancellation { handle.finish() }
            }
        }
        return candidates.firstOrNull() ?: throw BleException("no BE80 advertiser found")
    }

    /** TCP session + reconnect loop (FR-013); runs until [shutdown] or failure. */
    private suspend fun runSessionLoop() {
        val credentials = identityStore.credentials()
        mutableControl.value = mutableControl.value.copy(firmware = credentials?.firmware.orEmpty())
        while (!stopped.get()) {
            val callbacks = sessionCallbacks()
            val sessionOnce = CameraSession(identityStore.identity, tcp, io, callbacks)
            session = sessionOnce
            val outcome = runCatching { sessionOnce.runOnce(callbacks) }
            outcome.onFailure { error ->
                if (error is CancellationException) throw error
                L.w(TAG, "session interrupted: ${error.message}")
            }
            if (stopped.get()) return
            if (!wasEverConnected()) {
                throw BleException("tcp session never connected")
            }
            mutablePhase.value = AppPhase.Reconnecting
            mutableControl.value = mutableControl.value.copy(offline = true, recording = false)
            wifiLink.release()
            runCatching {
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
        onStatus = { status ->
            mutableControl.value = mutableControl.value.copy(
                recording = status.recording, seconds = status.seconds,
            )
        },
    )

    // ---- recenter / recalibrate (FR-006 / FR-009) -----------------------------

    private suspend fun doRecenter() {
        val current = session ?: return
        val streamed = motionStreamer
        // 1. UI feedback FIRST: recenter reads 0/0 immediately (user contract)
        mutableTarget.value = GimbalTarget(0f, 0f)
        // 2. stop streaming: the 30 Hz loop would keep pushing the old offset
        //    target and yank the gimbal off center
        streamed?.pauseForRebind()
        try {
            val outcome = runCatching { current.recenter() }
            outcome.onFailure { L.w(TAG, "recenter failed: ${it.message}") }
            if (outcome.isFailure) return
            // 3. brief settle wait — BACK_CENTER lands in ~1 s
            delay(RECENTER_SETTLE_MS)
            // 4. rebind to CENTER (0,0): BACK_CENTER semantics = home at level;
            //    bias window runs passively in the sensor callback (no freeze)
            streamed?.runBiasWindow()
            streamed?.rebind(GimbalAngle(GRF_ON_TARGET, 0f, 0f, 0f))
            mutableTarget.value = GimbalTarget(0f, 0f)
            mutableNotices.emit(CameraNotice.Recentered)
        } finally {
            streamed?.resumeFromRebind()
        }
    }

    private suspend fun doRecalibrate() {
        val current = session ?: return
        val streamed = motionStreamer
        streamed?.pauseForRebind()
        try {
            val pose = awaitSettledPose(current) ?: return
            streamed?.runBiasWindow()
            streamed?.rebind(pose)
            mutableNotices.emit(CameraNotice.Recalibrated)
        } finally {
            streamed?.resumeFromRebind()
        }
    }

    /**
     * Polls GET_ANGLE until the gimbal is AT CENTER (|yaw|,|pitch| < 2 deg)
     * or timeout. grf alone is not trustworthy right after BACK_CENTER: the
     * camera reports grf 0 while the head is still travelling, which once
     * rebound the offset to a mid-flight pose (gimbal -27 deg) and yanked
     * the gimbal right back.
     */
    private suspend fun awaitSettledPose(current: CameraSession): GimbalAngle? {
        val deadline = System.currentTimeMillis() + SETTLE_TIMEOUT_MS
        var last: GimbalAngle? = null
        while (System.currentTimeMillis() < deadline) {
            val angle = runCatching { current.getAngle() }.getOrNull()
            if (angle != null) {
                last = angle
                if (abs(angle.yaw) < SETTLE_EPS_DEG && abs(angle.pitch) < SETTLE_EPS_DEG) {
                    return angle
                }
            }
            delay(SETTLE_POLL_MS)
        }
        return last
    }

    // ---- helpers --------------------------------------------------------------

    private fun fail(key: String, error: Throwable) {
        L.w(TAG, "provisioning failed ($key): ${error.message}")
        mutableSteps.value = mutableSteps.value.copy(connecting = false, errorKey = key)
        mutablePhase.value = AppPhase.Failed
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
        const val SETTLE_TIMEOUT_MS = 5_000L
        const val SETTLE_POLL_MS = 200L
        const val GRF_ON_TARGET = 0L
        const val RECALIB_MARGIN_MS = 300L

        /** Wait matching the gyro bias window (~400 samples at game rate). */
        const val BIAS_WINDOW_WAIT_MS = 2000L

        /** Center tolerance for the settle check (deg). */
        const val SETTLE_EPS_DEG = 2.0f

        /** BACK_CENTER mechanical settle time before rebinding. */
        const val RECENTER_SETTLE_MS = 1_000L
    }
}
