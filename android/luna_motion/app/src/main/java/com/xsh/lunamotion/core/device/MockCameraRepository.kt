// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunamotion.core.device
import com.xsh.lunamotion.core.protocol.GimbalAngle
import com.xsh.lunamotion.feature.motion.MotionStreamer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * UI-SPEC oracle twin: reproduces the prototype's states/interactions/mock
 * tables exactly (same delays, same values) so interaction TCs generated from
 * the design draft run unchanged against the app in mock mode
 * (`am start --ez aad_mock true`, debug builds only). No hardware involved.
 */
class MockCameraRepository(
    private val scope: CoroutineScope,
) : CameraGateway,
    com.xsh.lunamotion.core.device.MotionLink {

    private val mutablePhase = MutableStateFlow(AppPhase.Idle)
    override val phase: StateFlow<AppPhase> = mutablePhase.asStateFlow()

    private val mutableSteps = MutableStateFlow(
        // UI-SPEC states.P1: s1 active, others pending
        ProvisionSteps(
            s1 = StepState.Active, s2 = StepState.Pending, s3 = StepState.Pending,
            s4 = StepState.Pending, s5 = StepState.Pending,
        ),
    )
    override val steps: StateFlow<ProvisionSteps> = mutableSteps.asStateFlow()

    private val mutableControl = MutableStateFlow(
        // UI-SPEC states.P2 defaults
        ControlState(firmware = "fw v1.1.22", recording = false, seconds = 0, offline = false),
    )
    override val control: StateFlow<ControlState> = mutableControl.asStateFlow()

    private val mutableTarget = MutableStateFlow(GimbalTarget(SPEC_YAW, SPEC_PITCH))
    override val target: StateFlow<GimbalTarget> = mutableTarget.asStateFlow()

    private val mutableNotices = MutableSharedFlow<CameraNotice>(extraBufferCapacity = 16)
    override val notices: SharedFlow<CameraNotice> = mutableNotices

    private var recordTicker: Job? = null

    /** mock.m_scan → m_keyx → m_confirm → m_wifi → m_tcp, same delays. */
    override fun connect() {
        if (mutablePhase.value == AppPhase.Provisioning) return
        mutablePhase.value = AppPhase.Provisioning
        mutableSteps.value = mutableSteps.value.copy(connecting = true, errorKey = null)
        scope.launch { runScriptedConnect() }
    }

    private suspend fun runScriptedConnect() {
        val steps = mutableSteps
        steps.value = steps.value.copy(s1 = StepState.Active)
        delay(M_SCAN_MS)
        steps.value = steps.value.copy(s1 = StepState.Done, s2 = StepState.Active)
        delay(M_KEYX_MS)
        steps.value = steps.value.copy(s2 = StepState.Done, s3 = StepState.Active)
        delay(M_CONFIRM_MS)
        steps.value = steps.value.copy(s3 = StepState.Done, s4 = StepState.Active)
        delay(M_WIFI_MS)
        steps.value = steps.value.copy(s4 = StepState.Done, s5 = StepState.Active)
        delay(M_TCP_MS)
        steps.value = steps.value.copy(s5 = StepState.Done, connecting = false)
        mutablePhase.value = AppPhase.Connected
    }

    override fun photo() {
        scope.launch {
            delay(M_PHOTO_MS)
            mutableNotices.emit(CameraNotice.PhotoTaken)
        }
    }

    /** custom: recordToggle — flips recording and ticks the seconds pill. */
    override fun recordToggle() {
        val recording = mutableControl.value.recording
        mutableControl.value = mutableControl.value.copy(recording = !recording, seconds = 0)
        recordTicker?.cancel()
        if (!recording) {
            mutableNotices.tryEmit(CameraNotice.RecordStarted)
            recordTicker = scope.launch {
                while (mutableControl.value.recording) {
                    delay(M_TICK_MS)
                    if (!mutableControl.value.recording) break
                    mutableControl.value = mutableControl.value.copy(seconds = mutableControl.value.seconds + 1)
                }
            }
        } else {
            mutableNotices.tryEmit(CameraNotice.RecordStopped)
        }
    }

    /** m_recenter: yaw/pitch → 0/0, same 700 ms delay. */
    override fun recenter() {
        scope.launch {
            delay(M_RECENTER_MS)
            mutableTarget.value = GimbalTarget(0f, 0f)
            mutableNotices.emit(CameraNotice.Recentered)
        }
    }

    override fun recalibrate() {
        scope.launch { mutableNotices.emit(CameraNotice.Recalibrated) }
    }

    /** Live-IMU tuning: the real MotionStreamer drives the displayed angles. */
    var motionStreamer: MotionStreamer? = null

    override fun startMotion() {
        motionStreamer?.start()
    }

    override fun stopMotion() {
        motionStreamer?.stop()
    }

    override fun shutdown() = Unit

    // ---- MotionLink (driven by MotionStreamer with live sensors) ----

    override fun setAngle(pitch: Float, yaw: Float) {
        mutableTarget.value = GimbalTarget(yaw, pitch)
    }

    override suspend fun getAngle(): GimbalAngle? =
        GimbalAngle(0, roll = 0f, pitch = mutableTarget.value.pitchDeg, yaw = mutableTarget.value.yawDeg)

    override suspend fun sendRecenter() {
        mutableTarget.value = GimbalTarget(0f, 0f)
    }

    private companion object {
        /** UI-SPEC states.P2 default angles. */
        const val SPEC_YAW = -32.5f
        const val SPEC_PITCH = 10.2f

        /** UI-SPEC mock table delays (m_scan..m_tcp, m_photo, m_recenter). */
        const val M_SCAN_MS = 900L
        const val M_KEYX_MS = 800L
        const val M_CONFIRM_MS = 1_300L
        const val M_WIFI_MS = 900L
        const val M_TCP_MS = 900L
        const val M_PHOTO_MS = 600L
        const val M_RECENTER_MS = 700L
        const val M_TICK_MS = 1_000L
    }
}
