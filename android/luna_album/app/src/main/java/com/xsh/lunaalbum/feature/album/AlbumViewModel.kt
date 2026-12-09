// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.album
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xsh.lunaalbum.core.device.AppPhase
import com.xsh.lunaalbum.core.device.CameraGateway
import com.xsh.lunaalbum.core.device.ControlState
import com.xsh.lunaalbum.core.di.SettingsStore
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.media.CameraFile
import com.xsh.lunaalbum.core.media.MediaCatalogState
import com.xsh.lunaalbum.core.media.MediaMediator
import com.xsh.lunaalbum.core.media.MediaSelection
import com.xsh.lunaalbum.core.media.TransfersState
import com.xsh.lunaalbum.feature.connect.ConnectUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * P1 相册 Tab UI state: connection view + catalog + selection + transfers,
 * all joined into one immutable snapshot (UI-SPEC states.P1 superset).
 */
data class AlbumUiState(
    val connect: ConnectUiState = ConnectUiState(),
    val control: ControlState = ControlState(),
    val view: AlbumView = AlbumView.Disconnected,
    val catalog: MediaCatalogState = MediaCatalogState(),
    val transfers: TransfersState = TransfersState(),
    val selectMode: Boolean = false,
    val selected: Set<String> = emptySet(),
    val storageSd: Boolean = false,
    val strategyRaw: Boolean = true,
) {
    /** UI-SPEC vars.select_label / storage_label / strategy_label. */
    val selectLabelOn: Boolean get() = selectMode
    val storageLabelOn: Boolean get() = storageSd
    val strategyLabelOn: Boolean get() = strategyRaw
    val selectAllLabelOn: Boolean get() = selected.isNotEmpty()
    val fileCount: Int get() = catalog.files.size
    val selectedFiles: List<CameraFile>
        get() = catalog.files.filter { it.id in selected }
}

enum class AlbumView { Disconnected, Connecting, Connected, Offline }

class AlbumViewModel(
    private val gateway: CameraGateway,
    private val media: MediaMediator,
    settingsStore: SettingsStore,
) : ViewModel() {

    private val tools = MutableStateFlow(
        ToolsState(strategyRaw = settingsStore.downloadStrategy == SettingsStore.STRATEGY_RAW),
    )

    val uiState: StateFlow<AlbumUiState> =
        combine(
            combine(gateway.phase, gateway.steps, gateway.control) { phase, steps, control ->
                SessionSnapshot(phase, steps, control)
            },
            combine(media.catalog, media.transfers, tools) { catalog, transfers, t ->
                MediaSnapshot(catalog, transfers, t)
            },
        ) { session, mediaSnapshot ->
            AlbumUiState(
                connect = ConnectUiState(session.steps, session.phase),
                control = session.control,
                view = viewOf(session.phase, session.control),
                catalog = mediaSnapshot.catalog,
                transfers = mediaSnapshot.transfers,
                selectMode = mediaSnapshot.tools.selectMode,
                selected = mediaSnapshot.tools.selected,
                storageSd = mediaSnapshot.tools.storageSd,
                strategyRaw = mediaSnapshot.tools.strategyRaw,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_MS), AlbumUiState())

    init {
        // m_load_list trigger: entering Connected reloads the catalog (FR-004)
        viewModelScope.launch {
            gateway.phase
                .filter { it == AppPhase.Connected }
                .distinctUntilChanged()
                .collect { media.refresh() }
        }
    }

    /** User event: start (or retry) the BLE bootstrap; permission-checked upstream. */
    fun onConnect() {
        gateway.connect()
    }

    /** FR-010: manual reconnect while the offline banner shows. */
    fun onReconnect() {
        gateway.reconnect()
    }

    fun onSelectToggle() {
        tools.update { it.copy(selectMode = !it.selectMode, selected = emptySet()) }
    }

    /** FR-015 long-press on a tile: enter selection and select it. */
    fun onTileLongPress(fileId: String) {
        tools.update {
            if (it.selectMode) {
                L.d(TAG, "long-press $fileId (already in select mode, selected=${it.selected.size})")
                it
            } else {
                L.d(TAG, "long-press $fileId -> enter selection")
                it.copy(selectMode = true, selected = setOf(fileId), selectEnteredAtMs = nowMs())
            }
        }
    }

    /**
     * FR-015 tap: toggle the check in select mode. Taps landing within
     * [DEBOUNCE_MS] of entering selection are the long-press gesture's own
     * release (the tile's clickable re-enables mid-gesture and fires a
     * spurious click) — ignored.
     */
    fun onTileTap(fileId: String) {
        tools.update {
            if (!it.selectMode) return@update it
            val gap = nowMs() - it.selectEnteredAtMs
            if (gap < DEBOUNCE_MS) {
                L.d(TAG, "tap $fileId ignored (spurious release, gap=${gap}ms)")
                return@update it
            }
            L.d(TAG, "tap $fileId toggle (gap=${gap}ms)")
            it.copy(selected = if (fileId in it.selected) it.selected - fileId else it.selected + fileId)
        }
    }

    /**
     * FR-015 drag-select: dragging over tiles applies the mode captured at
     * drag start (start tile unselected → add; start tile selected → remove).
     */
    fun onDragOver(fileIds: Collection<String>, removeMode: Boolean) {
        tools.update { toolsState ->
            val next = if (removeMode) toolsState.selected - fileIds else toolsState.selected + fileIds
            toolsState.copy(selected = next)
        }
    }

    /** FR-016 one-button semantics: 0 selected → all undownloaded, else same-day. */
    fun onSelectAll() {
        val files = uiState.value.catalog.files
        tools.update { toolsState ->
            val next = if (toolsState.selected.isEmpty()) {
                MediaSelection.selectAllUndownloaded(files)
            } else {
                val anchor = files.firstOrNull { it.id in toolsState.selected }?.id.orEmpty()
                MediaSelection.selectSameDay(files, anchor)
            }
            toolsState.copy(selected = next, selectMode = next.isNotEmpty())
        }
    }

    fun onStorageToggle() {
        val next = !tools.value.storageSd
        tools.update { it.copy(storageSd = next) }
        media.setLocation(next)
    }

    fun onStrategyToggle() {
        tools.update { it.copy(strategyRaw = !it.strategyRaw) }
    }

    /** FR-007: enqueue the current selection for download. */
    fun onDownload() {
        media.enqueueDownloads(uiState.value.selectedFiles)
    }

    /** FR-012 (dialog confirmed upstream): delete the current selection. */
    fun onDeleteConfirm() {
        media.deleteFiles(uiState.value.selectedFiles)
        tools.update { it.copy(selectMode = false, selected = emptySet()) }
    }

    private fun viewOf(phase: AppPhase, control: ControlState): AlbumView = when (phase) {
        AppPhase.Provisioning -> AlbumView.Connecting
        AppPhase.Connected -> AlbumView.Connected
        AppPhase.Reconnecting -> AlbumView.Offline
        else -> if (control.offline) AlbumView.Offline else AlbumView.Disconnected
    }

    /** combine 仅支持 5 路强类型重载，会话与媒体各并成快照再合并。 */
    private data class SessionSnapshot(
        val phase: AppPhase,
        val steps: com.xsh.lunaalbum.core.device.ProvisionSteps,
        val control: ControlState,
    )

    private data class MediaSnapshot(
        val catalog: MediaCatalogState,
        val transfers: TransfersState,
        val tools: ToolsState,
    )

    private data class ToolsState(
        val selectMode: Boolean = false,
        val selected: Set<String> = emptySet(),
        val selectEnteredAtMs: Long = 0L,
        val storageSd: Boolean = false,
        val strategyRaw: Boolean = true,
    )

    private fun nowMs(): Long = System.currentTimeMillis()

    private companion object {
        const val TAG = "AlbumVM"
        const val SUBSCRIBE_STOP_MS = 5_000L

        /** 长按手势抬起产生的假点击窗口（毫秒）。 */
        const val DEBOUNCE_MS = 600L
    }
}
