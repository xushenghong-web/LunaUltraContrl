// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.media
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * One camera media file as the UI sees it (UI-SPEC states.P1.files item).
 * Field names mirror the prototype's item fields so oracle TCs compare 1:1.
 */
data class CameraFile(
    /** Stable id == file name (nginx index has no other key). */
    val id: String,
    /** MP4 / LRV / JPG by extension (FR-004). */
    val kind: MediaKind,
    /** Full camera URI path, e.g. /storage_internal/DCIM/Camera01/VID_....mp4. */
    val uri: String,
    /** Shooting date label, e.g. 12-08 (nginx index date column, FR-016 same-day key). */
    val day: String,
    /** Caption line under the tile, e.g. 12-08 · 1.8G. */
    val caption: String,
    /** Duration label for videos (empty for photos → badge hidden). */
    val duration: String,
    /** Byte size from the index (K/M/G parsed), for MediaStore matching. */
    val sizeBytes: Long,
    /** Download status driving the tile's corner badge (FR-014). */
    val status: DownloadStatus,
) {
    /** Proxy counterpart for videos (LRV_<stamp>.lrv, FR-009). */
    fun proxyUri(): String? {
        if (kind != MediaKind.VIDEO) return null
        val proxyName = "LRV" + id.removePrefix("VID").removeSuffix(".mp4") + ".lrv"
        return uri.substringBeforeLast('/') + '/' + proxyName
    }
}

enum class MediaKind { VIDEO, PHOTO, FILE }

/** UI-SPEC tile_dl states: undown arrow / done check / dl ring + pct. */
sealed interface DownloadStatus {
    data object Undownloaded : DownloadStatus
    data object Downloaded : DownloadStatus
    data class Downloading(val pct: Int) : DownloadStatus
}

/** Media library list state (UI-SPEC vars.list_state). */
enum class ListState { LOADING, OK, EMPTY }

/** Catalog snapshot consumed by the album tab. */
data class MediaCatalogState(
    val state: ListState = ListState.LOADING,
    val files: List<CameraFile> = emptyList(),
)

/** One transfer row (UI-SPEC transfers item). */
data class TransferItem(
    val id: String,
    val name: String,
    val statusLabel: String = "0%",
    val pct: Int = 0,
)

/** Transfer panel state (UI-SPEC tp_summary + transfers). */
data class TransfersState(
    val active: Boolean = false,
    val summary: String = "",
    val items: List<TransferItem> = emptyList(),
)

/**
 * Media layer facade: listing (+ download-state resolution) and the transfer
 * queue. The mock twin reproduces the UI-SPEC script exactly; the real twin
 * rides the nginx directory index (Stage 2) with HTTP downloads joining in
 * Stage 4.
 */
interface MediaMediator {
    val catalog: StateFlow<MediaCatalogState>
    val transfers: StateFlow<TransfersState>

    /** One-shot media outcomes; the host maps them to toasts (UI-SPEC toasts). */
    val notices: SharedFlow<MediaNotice>

    /** Reloads the file list for the current storage location (FR-004). */
    fun refresh()

    /** Switches source location (FR-013; SD path needs Stage 3 calibration). */
    fun setLocation(sd: Boolean)

    /** Enqueues downloads (FR-007; real HTTP transfer lands in Stage 4). */
    fun enqueueDownloads(files: List<CameraFile>)

    /** Deletes files on the camera (FR-012; real cmd 12 lands in Stage 5). */
    fun deleteFiles(files: List<CameraFile>)
}

/** One-shot media outcomes; the host maps them to toasts (UI-SPEC toast actions). */
sealed interface MediaNotice {
    data object SavedToGallery : MediaNotice
    data object Deleted : MediaNotice
}
