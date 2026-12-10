// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.album
import android.graphics.Bitmap
import android.net.Uri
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
    val previewIndex: Int? = null,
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
    initialStrategyRaw: Boolean = true,
) : ViewModel() {

    constructor(
        gateway: CameraGateway,
        media: MediaMediator,
        settingsStore: SettingsStore,
    ) : this(
        gateway = gateway,
        media = media,
        initialStrategyRaw = settingsStore.downloadStrategy == SettingsStore.STRATEGY_RAW,
    )

    private val tools = MutableStateFlow(ToolsState(strategyRaw = initialStrategyRaw))

    private var dragSession: DragSession? = null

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
                previewIndex = mediaSnapshot.tools.previewIndex,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_MS), AlbumUiState())

    init {
        // FR-004 / FR-010: entering Connected reloads the catalog; leaving
        // Connected (disconnect/reconnecting/timeout) immediately clears
        // preview, selection, and visible media tiles.
        viewModelScope.launch {
            gateway.phase.collect { phase ->
                when (phase) {
                    AppPhase.Connected -> media.refresh()
                    AppPhase.Reconnecting, AppPhase.Idle, AppPhase.Failed -> {
                        dragSession = null
                        tools.update { it.copy(previewIndex = null, selectMode = false, selected = emptySet()) }
                        media.clear()
                    }
                    AppPhase.Provisioning -> Unit
                }
            }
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

    /**
     * FR-015 long-press drag start: captures pre-gesture selection and anchor
     * index so subsequent XY drags select/deselect the continuous range
     * `[anchor..current]` and sweeping back automatically unselects.
     */
    fun onDragSelectStart(anchorIndex: Int) {
        val files = uiState.value.catalog.files
        val file = files.getOrNull(anchorIndex) ?: return
        L.breadcrumb("tile_${file.id} long")
        tools.update { current ->
            val base = if (current.selectMode) current.selected else emptySet()
            val addMode = file.id !in base
            dragSession = DragSession(
                anchorIndex = anchorIndex,
                baseSelected = base,
                addMode = addMode,
                lastIndex = anchorIndex,
            )
            L.d(TAG, "drag-select start idx=$anchorIndex id=${file.id} addMode=$addMode base=${base.size}")
            val next = MediaSelection.applyDragRange(files, base, anchorIndex, anchorIndex, addMode)
            current.copy(selectMode = true, selected = next, selectEnteredAtMs = nowMs())
        }
    }

    /** FR-015 drag move: updates the continuous range from anchor to [currentIndex]. */
    fun onDragSelectMove(currentIndex: Int) {
        val session = dragSession
        val files = uiState.value.catalog.files
        if (session == null || currentIndex == session.lastIndex || currentIndex !in files.indices) return
        dragSession = session.copy(lastIndex = currentIndex)
        val next = MediaSelection.applyDragRange(
            files = files,
            baseSelected = session.baseSelected,
            anchorIndex = session.anchorIndex,
            currentIndex = currentIndex,
            addMode = session.addMode,
        )
        tools.update { it.copy(selectMode = true, selected = next) }
    }

    /** FR-015 drag end/cancel: closes the drag session and arms a brief tap guard. */
    fun onDragSelectEnd() {
        val ended = dragSession ?: return
        dragSession = null
        L.d(TAG, "drag-select end anchor=${ended.anchorIndex} last=${ended.lastIndex}")
        tools.update { it.copy(selectEnteredAtMs = nowMs()) }
    }

    /**
     * FR-011 / FR-015 tap:
     * - Outside select mode: opens P3 full-screen preview at the tapped item.
     * - In select mode: toggles selection (ignoring spurious taps within
     *   [DEBOUNCE_MS] of a long-press release).
     */
    fun onTileTap(fileId: String) {
        if (dragSession != null) return
        val files = uiState.value.catalog.files
        tools.update {
            if (!it.selectMode) {
                val index = files.indexOfFirst { f -> f.id == fileId }
                if (index >= 0) {
                    L.d(TAG, "tap $fileId -> open P3 preview idx=$index")
                    it.copy(previewIndex = index)
                } else {
                    it
                }
            } else {
                val gap = nowMs() - it.selectEnteredAtMs
                if (gap < DEBOUNCE_MS) {
                    L.d(TAG, "tap $fileId ignored (spurious release, gap=${gap}ms)")
                    it
                } else {
                    L.d(TAG, "tap $fileId toggle (gap=${gap}ms)")
                    it.copy(selected = if (fileId in it.selected) it.selected - fileId else it.selected + fileId)
                }
            }
        }
    }

    /** Closes P3 full-screen preview and returns to P1 grid. */
    fun onPreviewClose() {
        tools.update { it.copy(previewIndex = null) }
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

    /** FR-007/FR-009/R1.3: exit select mode, clear checkmarks, and enqueue downloads. */
    fun onDownload() {
        val files = uiState.value.selectedFiles
        if (files.isEmpty()) return
        tools.update { it.copy(selectMode = false, selected = emptySet()) }
        media.enqueueDownloads(files, preferRaw = tools.value.strategyRaw)
    }

    /** FR-011 P3 quick download for a single previewed file. */
    fun onDownloadSingle(file: CameraFile) {
        media.enqueueDownloads(listOf(file), preferRaw = tools.value.strategyRaw)
    }

    /** FR-012 (dialog confirmed upstream): delete the current selection. */
    fun onDeleteConfirm() {
        media.deleteFiles(uiState.value.selectedFiles)
        tools.update { it.copy(selectMode = false, selected = emptySet()) }
    }

    /** FR-011/FR-012 P3 quick delete for the currently previewed file. */
    fun onDeleteSingle(file: CameraFile) {
        media.deleteFiles(listOf(file))
    }

    /** Fast synchronous memory lookup for grid thumbnails (FR-006). */
    fun peekThumbnail(fileId: String): Bitmap? = media.peekThumbnail(fileId)

    /** Async thumbnail loader (memory → disk → cmd 11 NV12 / HTTP fallback). */
    suspend fun loadThumbnail(file: CameraFile): Bitmap? = media.loadThumbnail(file)

    /** Resolves local MediaStore URI when already downloaded (FR-011). */
    suspend fun resolveLocalMediaUri(file: CameraFile): Uri? = media.resolveLocalMediaUri(file)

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
        val previewIndex: Int? = null,
    )

    private data class DragSession(
        val anchorIndex: Int,
        val baseSelected: Set<String>,
        val addMode: Boolean,
        val lastIndex: Int,
    )

    private fun nowMs(): Long = System.currentTimeMillis()

    private companion object {
        const val TAG = "AlbumVM"
        const val SUBSCRIBE_STOP_MS = 5_000L

        /** 长按手势抬起产生的假点击保护窗口（毫秒）。 */
        const val DEBOUNCE_MS = 180L
    }
}
