// Kotlin guideline compliant (android-kotlin-standard)
// mock script delays, colors, and spec sizes are UI-SPEC constants — suppress
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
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
 * UI-SPEC oracle twin of the media layer (R1.4): reproduces the prototype's
 * loading, synthesized scenic thumbnails (7 of 8 filled, last left blank to
 * show placeholder fallback), single-line transfer relay, and 2 s auto-dismiss.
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

    private val mockThumbs = HashMap<String, Bitmap>()
    private var loadJob: Job? = null
    private var transferJob: Job? = null

    /** m_load_list: loading → 600 ms → the 8 spec files (f2 already done). */
    override fun refresh() {
        loadJob?.cancel()
        mutableCatalog.value = MediaCatalogState(state = ListState.LOADING)
        loadJob = scope.launch {
            delay(M_LOAD_MS)
            mutableCatalog.value = MediaCatalogState(state = ListState.OK, files = specFiles())
        }
    }

    override fun clear() {
        loadJob?.cancel()
        mutableCatalog.value = MediaCatalogState(state = ListState.EMPTY, files = emptyList())
    }

    override fun setLocation(sd: Boolean) {
        L.i(TAG, "mock setLocation(sd=$sd)")
    }

    /**
     * R1.3 single-line relay: queued items stay Undownloaded until their turn;
     * active item steps 15% → 62% → 100% (green ring → green check); bar
     * auto-dismisses 2 s after completion.
     */
    override fun enqueueDownloads(files: List<CameraFile>, preferRaw: Boolean) {
        if (files.isEmpty()) return
        transferJob?.cancel()
        transferJob = scope.launch {
            val total = files.size
            for ((index, file) in files.withIndex()) {
                val countLabel = "${index + 1}/$total"
                publishStep(file.id, countLabel, file.id, 15, "15%")
                delay(M_STEP_MS)
                publishStep(file.id, countLabel, file.id, 62, "62%")
                delay(M_STEP_MS)
                markCatalog(file.id, DownloadStatus.Downloaded)
            }
            mutableTransfers.value = TransfersState(
                active = true,
                countLabel = "$total/$total",
                currentName = "全部传输完成",
                statusLabel = "完成",
                pct = 100,
                isDownloading = false,
            )
            mutableNotices.tryEmit(MediaNotice.SavedToGallery)
            delay(AUTO_DISMISS_MS)
            mutableTransfers.value = TransfersState()
        }
    }

    override fun deleteFiles(files: List<CameraFile>) {
        val ids = files.map { it.id }.toSet()
        mutableCatalog.value = mutableCatalog.value.let { state ->
            val remaining = state.files.filter { it.id !in ids }
            val next = if (remaining.isEmpty()) ListState.EMPTY else state.state
            state.copy(files = remaining, state = next)
        }
        mutableNotices.tryEmit(MediaNotice.Deleted)
    }

    override fun peekThumbnail(fileId: String): Bitmap? = mockThumbs[fileId]

    override suspend fun loadThumbnail(file: CameraFile): Bitmap? {
        if (file.id == "VID_20261202_211203_000.mp4") return null
        return mockThumbs.getOrPut(file.id) { synthesizeThumb(file.id) }
    }

    private fun publishStep(fileId: String, countLabel: String, name: String, pct: Int, label: String) {
        markCatalog(fileId, DownloadStatus.Downloading(pct))
        mutableTransfers.value = TransfersState(
            active = true,
            countLabel = countLabel,
            currentName = name,
            statusLabel = label,
            pct = pct,
            isDownloading = true,
        )
    }

    private fun markCatalog(fileId: String, status: DownloadStatus) {
        mutableCatalog.value = mutableCatalog.value.let { state ->
            state.copy(files = state.files.map { if (it.id == fileId) it.copy(status = status) else it })
        }
    }

    private fun synthesizeThumb(fileId: String): Bitmap {
        val palettes = listOf(
            intArrayOf(0xFF1B3B5A.toInt(), 0xFFE07A5F.toInt(), 0xFF1E293B.toInt()),
            intArrayOf(0xFF0EA5E9.toInt(), 0xFF38BDF8.toInt(), 0xFF0F766E.toInt()),
            intArrayOf(0xFF312E81.toInt(), 0xFF6366F1.toInt(), 0xFF1E1B4B.toInt()),
            intArrayOf(0xFF14532D.toInt(), 0xFF22C55E.toInt(), 0xFF064E3B.toInt()),
            intArrayOf(0xFF7C2D12.toInt(), 0xFFF59E0B.toInt(), 0xFF451A03.toInt()),
            intArrayOf(0xFF0F172A.toInt(), 0xFF0284C7.toInt(), 0xFF1E293B.toInt()),
            intArrayOf(0xFF4C1D95.toInt(), 0xFFEC4899.toInt(), 0xFF1E1B4B.toInt()),
        )
        val palette = palettes[kotlin.math.abs(fileId.hashCode()) % palettes.size]
        val bmp = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, 240f, palette, null, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, 240f, 240f, paint)
        val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD9FDE68A.toInt() }
        canvas.drawCircle(164f, 76f, 24f, sun)
        return bmp
    }

    private companion object {
        const val TAG = "MockMedia"
        const val M_LOAD_MS = 600L
        const val M_STEP_MS = 700L
        const val AUTO_DISMISS_MS = 2_000L
    }
}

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
