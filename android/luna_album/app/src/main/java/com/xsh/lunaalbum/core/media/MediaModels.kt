// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.media

import android.graphics.Bitmap
import android.net.Uri
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * One camera media file as the UI sees it (UI-SPEC states.P1.files item).
 * Field names mirror the prototype's item fields so oracle TCs compare 1:1.
 */
data class CameraFile(
    /** Stable id == file name (cmd 38 / nginx index basename). */
    val id: String,
    /** MP4 / LRV / JPG by extension (FR-004). */
    val kind: MediaKind,
    /** Full camera URI path, e.g. /storage_internal/DCIM/Camera01/VID_....mp4. */
    val uri: String,
    /** Shooting date label, e.g. 12-08 (FR-016 same-day key). */
    val day: String,
    /** Caption line under the tile, e.g. 12-08 · 1.8G. */
    val caption: String,
    /** Duration label for videos (empty for photos → badge hidden). */
    val duration: String,
    /** Byte size from cmd 38 / index, for MediaStore matching. */
    val sizeBytes: Long,
    /** Download status driving the tile's corner badge (FR-014). */
    val status: DownloadStatus,
) {
    /** Full HTTP URL on the camera's session-gated nginx server. */
    fun httpUrl(): String {
        val normalized = if (uri.startsWith('/')) uri else "/$uri"
        return "http://192.168.42.1$normalized"
    }

    /** Proxy counterpart URI for videos (`LRV_<stamp>.lrv`, FR-009/FR-011). */
    fun proxyUri(): String? {
        if (kind != MediaKind.VIDEO) return null
        val proxyName = "LRV" + id.removePrefix("VID").removeSuffix(".mp4") + ".lrv"
        return uri.substringBeforeLast('/') + '/' + proxyName
    }

    /** Full HTTP URL for the 720p proxy clip, or null for non-videos. */
    fun proxyHttpUrl(): String? {
        val proxy = proxyUri() ?: return null
        val normalized = if (proxy.startsWith('/')) proxy else "/$proxy"
        return "http://192.168.42.1$normalized"
    }
}

enum class MediaKind { VIDEO, PHOTO, FILE }

/** UI-SPEC tile_dl states (R1.3): arrow / arrow + green progress ring / green check. */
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

/**
 * Single-line transfer bar state (R1.3 FR-007): never stacks rows per file;
 * displays only the active item and auto-dismisses 2 s after a clean batch.
 */
data class TransfersState(
    val active: Boolean = false,
    val countLabel: String = "",
    val currentName: String = "",
    val statusLabel: String = "",
    val pct: Int = 0,
    val hasFailure: Boolean = false,
    val isDownloading: Boolean = false,
)

/**
 * Media layer facade: listing (+ download-state resolution), thumbnails
 * (FR-006), local MediaStore URI lookup (FR-011), and single-line transfer queue
 * (FR-007/FR-008/FR-009).
 */
interface MediaMediator {
    val catalog: StateFlow<MediaCatalogState>
    val transfers: StateFlow<TransfersState>

    /** One-shot media outcomes; the host maps them to toasts (UI-SPEC toasts). */
    val notices: SharedFlow<MediaNotice>

    /** Reloads the file list for the current storage location (FR-004). */
    fun refresh()

    /** Clears visible catalog items immediately on camera disconnect (FR-010). */
    fun clear() {}

    /** Switches source location (FR-013). */
    fun setLocation(sd: Boolean)

    /** Enqueues downloads (FR-007/FR-009; [preferRaw] false prefers `.lrv` proxy for videos). */
    fun enqueueDownloads(files: List<CameraFile>, preferRaw: Boolean = true)

    /** Deletes files on the camera (FR-012). */
    fun deleteFiles(files: List<CameraFile>)

    /** Fast synchronous memory lookup for grid thumbnails (FR-006). */
    fun peekThumbnail(fileId: String): Bitmap? = null

    /** Loads a grid thumbnail (memory → disk → cmd 11 NV12 / HTTP photo fallback). */
    suspend fun loadThumbnail(file: CameraFile): Bitmap? = null

    /** Resolves an already-downloaded file's MediaStore [Uri] for local preview (FR-011). */
    suspend fun resolveLocalMediaUri(file: CameraFile): Uri? = null
}

/** One-shot media outcomes; the host maps them to toasts (UI-SPEC toast actions). */
sealed interface MediaNotice {
    data object SavedToGallery : MediaNotice
    data object Deleted : MediaNotice
    data class DownloadFailed(val detail: String) : MediaNotice
}
