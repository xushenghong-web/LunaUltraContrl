// Kotlin guideline compliant (android-kotlin-standard)
// 55/100 and step delays are UI-SPEC mock-script values — suppress
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.media
import com.xsh.lunaalbum.core.log.L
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
 * UI-SPEC oracle twin of the media layer: m_load_list, downloadAll and
 * deleteSelected reproduce the prototype's script exactly (same delays,
 * same values) so interaction TCs generated from the design draft run
 * unchanged in mock mode. No hardware, no HTTP.
 */
class MockMediaMediator(
    private val scope: CoroutineScope,
) : MediaMediator {

    private val mutableCatalog = MutableStateFlow(MediaCatalogState(state = ListState.LOADING))
    override val catalog: StateFlow<MediaCatalogState> = mutableCatalog.asStateFlow()

    private val mutableTransfers = MutableStateFlow(TransfersState())
    override val transfers: StateFlow<TransfersState> = mutableTransfers.asStateFlow()

    private val mutableNotices = MutableSharedFlow<MediaNotice>(extraBufferCapacity = 8)
    override val notices: SharedFlow<MediaNotice> = mutableNotices

    private var loadJob: Job? = null

    /** m_load_list: loading → 600 ms → the 8 spec files (f2 already done). */
    override fun refresh() {
        loadJob?.cancel()
        mutableCatalog.value = MediaCatalogState(state = ListState.LOADING)
        loadJob = scope.launch {
            delay(M_LOAD_MS)
            mutableCatalog.value = MediaCatalogState(state = ListState.OK, files = specFiles())
        }
    }

    override fun setLocation(sd: Boolean) {
        L.i(TAG, "mock setLocation(sd=$sd) — same list; SD path lands with Stage 3 calibration")
    }

    /** custom downloadAll: 0% → 55% → 100% per file, 600 ms per step. */
    override fun enqueueDownloads(files: List<CameraFile>) {
        if (files.isEmpty()) return
        val items = files.map { TransferItem(id = it.id, name = it.id) }
        val updated = mutableCatalog.value.files.associateBy { it.id }.toMutableMap()
        files.forEach { updated[it.id] = it.withStatus(DownloadStatus.Downloading(0)) }
        mutableCatalog.value = mutableCatalog.value.copy(
            files = mutableCatalog.value.files.map { updated[it.id] ?: it },
        )
        mutableTransfers.value = TransfersState(active = true, items = items)
        publishSummary()
        var index = 0
        scope.launch {
            while (index < items.size) {
                val item = items[index]
                delay(M_STEP_MS)
                step(item.id, 55)
                delay(M_STEP_MS)
                step(item.id, 100)
                index += 1
            }
            mutableNotices.tryEmit(MediaNotice.SavedToGallery)
        }
    }

    private fun step(id: String, pct: Int) {
        mutableTransfers.value = mutableTransfers.value.let { state ->
            state.copy(items = state.items.map {
                // UI-SPEC transfers item: status_label "完成" at the end
                if (it.id == id) {
                    it.copy(pct = pct, statusLabel = if (pct >= 100) "完成" else "$pct%")
                } else {
                    it
                }
            })
        }
        val status = if (pct >= 100) DownloadStatus.Downloaded else DownloadStatus.Downloading(pct)
        mutableCatalog.value = mutableCatalog.value.let { state ->
            state.copy(files = state.files.map {
                if (it.id == id) it.withStatus(status) else it
            })
        }
        publishSummary()
    }

    private fun publishSummary() {
        val state = mutableTransfers.value
        val done = state.items.count { it.pct >= 100 }
        val active = state.items.firstOrNull { it.pct < 100 }
        mutableTransfers.value = state.copy(
            summary = "传输 $done/${state.items.size}" + (active?.let { " · ${it.statusLabel}" } ?: ""),
        )
    }

    /** custom deleteSelected: remove from the list, keep counts consistent. */
    override fun deleteFiles(files: List<CameraFile>) {
        val ids = files.map { it.id }.toSet()
        mutableCatalog.value = mutableCatalog.value.let { state ->
            val remaining = state.files.filter { it.id !in ids }
            val next = if (remaining.isEmpty()) ListState.EMPTY else state.state
            state.copy(files = remaining, state = next)
        }
        mutableNotices.tryEmit(MediaNotice.Deleted)
    }

    private companion object {
        const val TAG = "MockMedia"
        const val M_LOAD_MS = 600L
        const val M_STEP_MS = 600L
    }
}

private fun CameraFile.withStatus(next: DownloadStatus): CameraFile = copy(status = next)

/** UI-SPEC states.P1.files — 8 items, f2 already downloaded (done badge demo). */
internal fun specFiles(): List<CameraFile> {
    val base = "/storage_internal/DCIM/Camera01"
    val video = { n: String, day: String, cap: String, dur: String, bytes: Long, st: DownloadStatus ->
        CameraFile(n, MediaKind.VIDEO, "$base/$n", day, cap, dur, bytes, st)
    }
    val photo = { n: String, day: String, cap: String, bytes: Long, st: DownloadStatus ->
        CameraFile(n, MediaKind.PHOTO, "$base/$n", day, cap, "", bytes, st)
    }
    val down = DownloadStatus.Downloaded
    val undown = DownloadStatus.Undownloaded
    return listOf(
        video("VID_20261208_153000_007.mp4", "12-08", "12-08 · 1.8G", "12:34", G18, undown),
        photo("IMG_20261208_143210_006.jpg", "12-08", "12-08 · 4.1M", M41, down),
        video("VID_20261207_094630_005.mp4", "12-07", "12-07 · 2.4G", "08:12", G24, undown),
        video("VID_20261206_172015_004.mp4", "12-06", "12-06 · 956M", "05:47", M956, undown),
        photo("IMG_20261205_161008_003.jpg", "12-05", "12-05 · 3.8M", M38, undown),
        video("VID_20261204_120650_002.mp4", "12-04", "12-04 · 1.2G", "10:03", G12, undown),
        photo("IMG_20261203_101740_001.jpg", "12-03", "12-03 · 4.5M", M45, undown),
        video("VID_20261202_211203_000.mp4", "12-02", "12-02 · 2.1G", "15:26", G21, undown),
    )
}

private const val M41 = 4_300_000L
private const val M38 = 3_990_000L
private const val M45 = 4_720_000L
private const val M956 = 1_002_000_000L
private const val G12 = 1_288_000_000L
private const val G18 = 1_933_000_000L
private const val G21 = 2_255_000_000L
private const val G24 = 2_577_000_000L
