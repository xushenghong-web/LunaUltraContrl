// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.album
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xsh.lunaalbum.core.device.AppPhase
import com.xsh.lunaalbum.core.device.CameraGateway
import com.xsh.lunaalbum.core.device.ControlState
import com.xsh.lunaalbum.core.di.SettingsStore
import com.xsh.lunaalbum.feature.connect.ConnectUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * P1 相册 Tab UI state: connection view (card vs library) plus the bottom
 * tools row state. Media grid/transfer fields join with the catalog layer
 * (Stage 2); the library body shows the loading hint until then.
 */
data class AlbumUiState(
    val connect: ConnectUiState = ConnectUiState(),
    val control: ControlState = ControlState(),
    val view: AlbumView = AlbumView.Disconnected,
    val selectMode: Boolean = false,
    val storageSd: Boolean = false,
    val strategyRaw: Boolean = true,
) {
    /** UI-SPEC vars.select_label / storage_label / strategy_label. */
    val selectLabelOn: Boolean get() = selectMode
    val storageLabelOn: Boolean get() = storageSd
    val strategyLabelOn: Boolean get() = strategyRaw
}

enum class AlbumView { Disconnected, Connecting, Connected, Offline }

class AlbumViewModel(
    private val gateway: CameraGateway,
    settingsStore: SettingsStore,
) : ViewModel() {

    private val tools = MutableStateFlow(
        ToolsState(strategyRaw = settingsStore.downloadStrategy == SettingsStore.STRATEGY_RAW),
    )

    val uiState: StateFlow<AlbumUiState> =
        combine(gateway.phase, gateway.steps, gateway.control, tools) { phase, steps, control, t ->
            AlbumUiState(
                connect = ConnectUiState(steps, phase),
                control = control,
                view = viewOf(phase, control),
                selectMode = t.selectMode,
                storageSd = t.storageSd,
                strategyRaw = t.strategyRaw,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_MS), AlbumUiState())

    /** User event: start (or retry) the BLE bootstrap; permission-checked upstream. */
    fun onConnect() {
        gateway.connect()
    }

    /** FR-010: manual reconnect while the offline banner shows. */
    fun onReconnect() {
        gateway.reconnect()
    }

    fun onSelectToggle() {
        tools.update { it.copy(selectMode = !it.selectMode) }
    }

    fun onStorageToggle() {
        tools.update { it.copy(storageSd = !it.storageSd) }
    }

    fun onStrategyToggle() {
        tools.update { it.copy(strategyRaw = !it.strategyRaw) }
    }

    private fun viewOf(phase: AppPhase, control: ControlState): AlbumView = when (phase) {
        AppPhase.Provisioning -> AlbumView.Connecting
        AppPhase.Connected -> AlbumView.Connected
        AppPhase.Reconnecting -> AlbumView.Offline
        else -> if (control.offline) AlbumView.Offline else AlbumView.Disconnected
    }

    private data class ToolsState(
        val selectMode: Boolean = false,
        val storageSd: Boolean = false,
        val strategyRaw: Boolean = true,
    )

    private companion object {
        const val SUBSCRIBE_STOP_MS = 5_000L
    }
}
