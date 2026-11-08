// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunamotion.feature.control
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xsh.lunamotion.core.device.AppPhase
import com.xsh.lunamotion.core.device.CameraGateway
import com.xsh.lunamotion.core.device.CameraNotice
import com.xsh.lunamotion.core.device.ControlState
import com.xsh.lunamotion.core.device.GimbalTarget
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** P2 UI state: control status + displayed target + connectivity. */
data class ControlUiState(
    val control: ControlState = ControlState(),
    val target: GimbalTarget = GimbalTarget(0f, 0f),
    val phase: AppPhase = AppPhase.Idle,
) {
    val offline: Boolean get() = control.offline || phase == AppPhase.Reconnecting
    val connected: Boolean get() = !offline
}

class ControlViewModel(private val gateway: CameraGateway) : ViewModel() {

    val uiState: StateFlow<ControlUiState> =
        combine(gateway.control, gateway.target, gateway.phase) { control, target, phase ->
            ControlUiState(control, target, phase)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_MS), ControlUiState())

    /** One-shot outcomes from the gateway (photo/recenter/record...). */
    val notices: SharedFlow<CameraNotice> = gateway.notices

    fun onRecenter() = gateway.recenter()

    fun onRecalibrate() = gateway.recalibrate()

    fun onPhoto() = gateway.photo()

    fun onRecordToggle() = gateway.recordToggle()

    fun onStartMotion() = gateway.startMotion()

    fun onStopMotion() = gateway.stopMotion()

    /** "MM:SS" for the record pill (UI-SPEC rec_time). */
    fun formatSeconds(seconds: Long): String {
        val clamped = seconds.coerceAtLeast(0)
        return "%02d:%02d".format(clamped / SECONDS_PER_MINUTE, clamped % SECONDS_PER_MINUTE)
    }

    private companion object {
        const val SUBSCRIBE_STOP_MS = 5_000L
        const val SECONDS_PER_MINUTE = 60L
    }
}
