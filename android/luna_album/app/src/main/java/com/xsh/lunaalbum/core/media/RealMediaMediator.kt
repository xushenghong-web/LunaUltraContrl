// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.media
import android.content.ContentResolver
import android.content.Context
import android.provider.MediaStore
import com.xsh.lunaalbum.core.device.CameraGateway
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.util.suspendRunCatching
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Real media layer: nginx directory index over HTTP (FR-004, insta360-
 * luna-downloader-verified route) + MediaStore download-state resolution
 * (FR-014, system media library as the source of truth). HTTP transfers
 * (Stage 4) and camera-side delete (Stage 5) join on this session-gated
 * channel later; until then those entry points log and stay inert.
 */
class RealMediaMediator(
    context: Context,
    private val gateway: CameraGateway,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : MediaMediator {

    private val resolver: ContentResolver = context.contentResolver

    private val mutableCatalog = MutableStateFlow(MediaCatalogState(state = ListState.LOADING))
    override val catalog: StateFlow<MediaCatalogState> = mutableCatalog.asStateFlow()

    private val mutableTransfers = MutableStateFlow(TransfersState())
    override val transfers: StateFlow<TransfersState> = mutableTransfers.asStateFlow()

    private val mutableNotices = MutableSharedFlow<MediaNotice>(extraBufferCapacity = 8)
    override val notices: SharedFlow<MediaNotice> = mutableNotices

    @Volatile
    private var sdCard = false

    override fun refresh() {
        mutableCatalog.value = MediaCatalogState(state = ListState.LOADING)
        scope.launch(io) {
            // Primary: cmd 38 over the UCD2 session (fw 1.2.7 closed the nginx
            // autoindex — every directory path answers 403); nginx remains the
            // fallback for older firmware.
            val outcome = suspendRunCatching { gateway.fileList() }.getOrNull()
                ?: suspendRunCatching { fetchIndex() }
            outcome.onSuccess { files ->
                val resolved = resolveDownloadStates(files)
                L.i(TAG, "catalog: ${resolved.size} files")
                mutableCatalog.value = MediaCatalogState(
                    state = if (resolved.isEmpty()) ListState.EMPTY else ListState.OK,
                    files = resolved,
                )
            }.onFailure { error ->
                L.w(TAG, "catalog fetch failed: ${error.message}")
                mutableCatalog.value = MediaCatalogState(state = ListState.EMPTY)
            }
        }
    }

    override fun setLocation(sd: Boolean) {
        sdCard = sd
        L.i(TAG, "setLocation(sd=$sd); SD index path needs Stage 3 calibration")
        refresh()
    }

    override fun enqueueDownloads(files: List<CameraFile>) {
        // Stage 4: HTTP GET + Range resume + MediaStore insert (FR-007/008).
        L.w(TAG, "enqueueDownloads(${files.size}) — real transfer lands in Stage 4")
    }

    override fun deleteFiles(files: List<CameraFile>) {
        // Stage 5: cmd 12 DELETE_FILES, field 1 = full URI (FR-012).
        L.w(TAG, "deleteFiles(${files.size}) — real delete lands in Stage 5")
    }

    /** GET the nginx index page for the current location. */
    private suspend fun fetchIndex(): List<CameraFile> = withContext(io) {
        val path = if (sdCard) SD_PATH else INTERNAL_PATH
        val url = "http://$CAMERA_HOST$path/"
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = HTTP_TIMEOUT_MS.toInt()
            readTimeout = HTTP_TIMEOUT_MS.toInt()
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            val code = connection.responseCode
            if (code != HTTP_OK) throw IOException("index HTTP $code (session gate: 401 without TCP)")
            val html = connection.inputStream.bufferedReader().use { it.readText() }
            L.i(TAG, "index fetched: HTTP $code, ${html.length}B, head=${html.take(LOG_HEAD_CHARS)}")
            val parsed = NginxIndexParser.parse(html, url.trimEnd('/'))
            L.i(TAG, "index parsed: ${parsed.size} files")
            parsed
        } finally {
            connection.disconnect()
        }
    }

    /**
     * FR-014: the system media library is the truth source — a file counts
     * as downloaded when a same-name entry exists within ±3% byte size.
     * The tolerance exists because nginx index sizes are rounded K/M/G
     * values, so exact byte equality against MediaStore SIZE never matches.
     */
    private fun resolveDownloadStates(files: List<CameraFile>): List<CameraFile> {
        val byName = queryMediaSizes(files.map { it.id })
        return files.map { file ->
            val stored = byName[file.id]
            if (stored != null && withinTolerance(file.sizeBytes, stored)) {
                file.copy(status = DownloadStatus.Downloaded)
            } else {
                file
            }
        }
    }

    private fun queryMediaSizes(names: List<String>): Map<String, Long> {
        if (names.isEmpty()) return emptyMap()
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} IN (${
            List(names.size) { "?" }.joinToString(",")
        })"
        val result = mutableMapOf<String, Long>()
        resolver.query(
            MediaStore.Files.getContentUri("external"),
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE),
            selection,
            names.toTypedArray(),
            null,
        )?.use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            while (cursor.moveToNext()) {
                result[cursor.getString(nameIndex)] = cursor.getLong(sizeIndex)
            }
        }
        return result
    }

    private fun withinTolerance(expected: Long, stored: Long): Boolean {
        if (expected <= 0 || stored <= 0) return false
        val diff = kotlin.math.abs(expected - stored)
        return diff * HUNDRED_PCT <= expected * SIZE_TOLERANCE_PCT
    }

    private companion object {
        const val TAG = "RealMedia"
        const val CAMERA_HOST = "192.168.42.1"
        const val INTERNAL_PATH = "/storage_internal/DCIM/Camera01"
        // Stage 3 校准项：SD 卡索引路径前缀（实机探测后回填）

        const val SD_PATH = "/storage_sd/DCIM/Camera01"
        const val USER_AGENT = "LunaAlbum/1.0"
        const val HTTP_TIMEOUT_MS = 10_000L
        const val HTTP_OK = 200
        const val SIZE_TOLERANCE_PCT = 3L
        const val LOG_HEAD_CHARS = 300
        const val HUNDRED_PCT = 100L
    }
}
