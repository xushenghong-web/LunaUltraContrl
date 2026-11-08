// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunamotion.core.device
import com.xsh.lunamotion.core.protocol.GimbalAngle
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * UI-facing gateway to the camera: provisioning orchestration, control state,
 * and the motion link. The real implementation drives BLE bootstrap + Wi-Fi
 * join + TCP session; the mock reproduces the UI-SPEC oracle exactly for
 * `am start --ez aad_mock true` (debug builds only).
 */
interface CameraGateway {
    val phase: StateFlow<AppPhase>
    val steps: StateFlow<ProvisionSteps>
    val control: StateFlow<ControlState>
    val target: StateFlow<GimbalTarget>
    val notices: SharedFlow<CameraNotice>

    fun connect()
    fun photo()
    fun recordToggle()
    fun recenter()
    fun recalibrate()
    fun startMotion()
    fun stopMotion()
    fun shutdown()
}

/** High-level app phase; P1 shows Idle/Provisioning/Failed, P2 Connected. */
enum class AppPhase { Idle, Provisioning, Connected, Reconnecting, Failed }

enum class StepState { Pending, Active, Done }

/** P1 five-step pipeline state (UI-SPEC s1..s5 via data-when dots). */
data class ProvisionSteps(
    val s1: StepState = StepState.Pending,
    val s2: StepState = StepState.Pending,
    val s3: StepState = StepState.Pending,
    val s4: StepState = StepState.Pending,
    val s5: StepState = StepState.Pending,
    val connecting: Boolean = false,
    val errorKey: String? = null,
)

/** P2 top-bar + record state; mirrors UI-SPEC states.P2 vars. Link text is
 *  composed from string resources by the UI (connected vs reconnecting). */
data class ControlState(
    val firmware: String = "",
    val recording: Boolean = false,
    val seconds: Long = 0,
    val offline: Boolean = false,
    val sourceLabel: String = "",
)

/** Commanded gimbal target shown in the angle card. */
data class GimbalTarget(val yawDeg: Float, val pitchDeg: Float)

/** One-shot user-visible outcomes; ViewModels map them to strings. */
sealed interface CameraNotice {
    data object PhotoTaken : CameraNotice
    data object Recentered : CameraNotice
    data object Recalibrated : CameraNotice
    data object RecordStarted : CameraNotice
    data object RecordStopped : CameraNotice
}

/** Stable failure keys; strings.xml maps them to user text. */
object FailureKeys {
    const val BLE_SCAN = "err_ble_scan"
    const val BLE_GATT = "err_ble_gatt"
    const val KEY_EXCHANGE = "err_key_exchange"
    const val NEED_CONFIRM = "err_need_confirm"
    const val AUTH_REJECTED = "err_auth_rejected"
    const val NO_CREDENTIALS = "err_no_credentials"
    const val WIFI_CONNECT = "err_wifi_connect"
    const val TCP_CONNECT = "err_tcp_connect"
    const val PERMISSION = "err_permission"
}

/** Motion link used by the motion streamer (real session or mock). */
interface MotionLink {
    fun setAngle(pitch: Float, yaw: Float)
    suspend fun getAngle(): GimbalAngle?
    suspend fun sendRecenter()
}
