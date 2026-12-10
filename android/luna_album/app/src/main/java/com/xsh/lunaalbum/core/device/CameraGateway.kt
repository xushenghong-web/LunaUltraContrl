// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.device
import com.xsh.lunaalbum.core.media.CameraFile
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * UI-facing gateway to the camera: provisioning orchestration and connection
 * state (the album app has no capture/gimbal controls — media listing and
 * transfer join as their own layer in Stage 2). The real implementation
 * drives BLE bootstrap + Wi-Fi join + TCP session; the mock reproduces the
 * UI-SPEC oracle script for `am start --ez aad_mock true` (debug builds only).
 */
interface CameraGateway {
    val phase: StateFlow<AppPhase>
    val steps: StateFlow<ProvisionSteps>
    val control: StateFlow<ControlState>
    val notices: SharedFlow<CameraNotice>

    fun connect()

    /** FR-010 manual "reconnect now" while the banner shows reconnecting. */
    fun reconnect()

    /**
     * FR-004 file list (cmd 38, empty body — the nginx autoindex is off on
     * fw 1.2.7). Fails when the session is down; callers fall back to HTTP.
     */
    suspend fun fileList(): Result<List<CameraFile>>

    /**
     * FR-006 raw thumbnail payload via cmd 11 (`extra_type = 2`, 40-byte header
     * + NV12). Fails when disconnected or unsupported.
     */
    suspend fun fileThumbnail(uri: String): Result<ByteArray>

    fun shutdown()
}

/** High-level app phase; P1 shows Idle/Provisioning/Failed, Connected when up. */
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

/** P1 status bar state; mirrors UI-SPEC states.P1 vars. Link text is
 *  composed from string resources by the UI (connected vs reconnecting). */
data class ControlState(
    val firmware: String = "",
    val offline: Boolean = false,
    val reconnectAttempt: Int = 0,
    val reconnectMax: Int = 0,
)

/** One-shot user-visible outcomes; ViewModels map them to strings. */
sealed interface CameraNotice {
    data object Reconnected : CameraNotice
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
    const val VPN_ACTIVE = "err_vpn_active"
    const val RECONNECT_TIMEOUT = "err_reconnect_timeout"
}
