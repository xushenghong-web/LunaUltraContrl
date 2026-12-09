// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.connect
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xsh.lunaalbum.core.device.AppPhase
import com.xsh.lunaalbum.core.device.CameraGateway
import com.xsh.lunaalbum.core.device.ProvisionSteps
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** P1 connect-card UI state: gateway flows joined into one immutable snapshot. */
data class ConnectUiState(
    val steps: ProvisionSteps = ProvisionSteps(),
    val phase: AppPhase = AppPhase.Idle,
) {
    /** data-bind conn_label semantics: idle 开始 / running 连接中 / failed 重新连接. */
    val connecting: Boolean get() = steps.connecting && phase != AppPhase.Failed
}

class ConnectViewModel(private val gateway: CameraGateway) : ViewModel() {

    val uiState: StateFlow<ConnectUiState> =
        combine(gateway.steps, gateway.phase) { steps, phase ->
            ConnectUiState(steps, phase)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_MS), ConnectUiState())

    /** User event: start (or retry) the BLE bootstrap; permission-checked upstream. */
    fun onConnect() {
        gateway.connect()
    }

    private companion object {
        const val SUBSCRIBE_STOP_MS = 5_000L
    }
}
