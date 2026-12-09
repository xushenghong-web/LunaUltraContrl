// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.media

import com.xsh.lunaalbum.core.log.L
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Result of one resumable HTTP download into a `.part` staging file. */
data class DownloadResult(
    val file: File,
    val totalBytes: Long,
    val resumedFromBytes: Long,
)

/** Non-retryable HTTP status error (e.g. 404 when a clip has no `.lrv` proxy). */
class HttpStatusException(
    val statusCode: Int,
    message: String,
) : IOException(message)

/**
 * Resumable HTTP downloader for camera media files (FR-007).
 *
 * Uses `Range: bytes=<existing>-` against the camera's session-gated nginx
 * endpoint (`http://192.168.42.1<uri>`). Partial files persist under the app's
 * private `filesDir/downloads/` directory so process restarts or link drops
 * resume without losing bytes.
 */
class MediaDownloader(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val connectionFactory: (String) -> HttpURLConnection = ::defaultConnection,
) {

    /**
     * Downloads [url] into [partFile], resuming from its current length when
     * non-empty. [expectedSize] (bytes from cmd 38) allows skipping the network
     * round-trip when the staging file is already complete.
     */
    suspend fun download(
        url: String,
        partFile: File,
        expectedSize: Long,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): DownloadResult = withContext(io) {
        partFile.parentFile?.mkdirs()
        val existing = if (partFile.exists()) partFile.length() else 0L
        executeTransfer(url, partFile, existing, expectedSize, onProgress)
    }

    private suspend fun executeTransfer(
        url: String,
        partFile: File,
        existing: Long,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit,
    ): DownloadResult {
        val connection = connectionFactory(url)
        try {
            if (existing > 0L) {
                connection.setRequestProperty(HEADER_RANGE, "bytes=$existing-")
            }
            val code = connection.responseCode
            return handleResponse(connection, code, url, partFile, existing, expectedSize, onProgress)
        } finally {
            connection.disconnect()
        }
    }

    @Suppress("LongParameterList")
    private suspend fun handleResponse(
        connection: HttpURLConnection,
        code: Int,
        url: String,
        partFile: File,
        existing: Long,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit,
    ): DownloadResult = when (code) {
        HTTP_PARTIAL -> streamBody(
            connection = connection,
            partFile = partFile,
            append = true,
            startBytes = existing,
            totalBytes = resolvePartialTotal(connection, existing, expectedSize),
            onProgress = onProgress,
        )
        HTTP_OK -> streamBody(
            connection = connection,
            partFile = partFile,
            append = false,
            startBytes = 0L,
            totalBytes = resolveFullTotal(connection, expectedSize),
            onProgress = onProgress,
        )
        HTTP_RANGE_NOT_SATISFIABLE -> handleRangeNotSatisfiable(
            connection = connection,
            url = url,
            partFile = partFile,
            existing = existing,
            expectedSize = expectedSize,
            onProgress = onProgress,
        )
        else -> throw HttpStatusException(code, "HTTP $code for $url")
    }

    @Suppress("LongParameterList")
    private suspend fun handleRangeNotSatisfiable(
        connection: HttpURLConnection,
        url: String,
        partFile: File,
        existing: Long,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit,
    ): DownloadResult {
        val serverTotal = parseContentRangeTotal(connection.getHeaderField(HEADER_CONTENT_RANGE))
        if (serverTotal > 0L && existing == serverTotal) {
            onProgress(existing, serverTotal)
            return DownloadResult(partFile, serverTotal, existing)
        }
        L.w(TAG, "HTTP 416 for ${partFile.name} (existing=$existing, total=$serverTotal), retrying from byte 0")
        partFile.delete()
        return executeTransfer(url, partFile, 0L, expectedSize, onProgress)
    }

    @Suppress("LongParameterList")
    private suspend fun streamBody(
        connection: HttpURLConnection,
        partFile: File,
        append: Boolean,
        startBytes: Long,
        totalBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ): DownloadResult {
        onProgress(startBytes, totalBytes)
        val downloaded = connection.inputStream.use { input ->
            FileOutputStream(partFile, append).use { output ->
                copyWithProgress(input, output, startBytes, totalBytes, onProgress)
            }
        }
        if (totalBytes > 0L && downloaded < totalBytes) {
            throw IOException("truncated stream for ${partFile.name}: $downloaded/$totalBytes")
        }
        val finalTotal = if (totalBytes > 0L) totalBytes else downloaded
        onProgress(downloaded, finalTotal)
        return DownloadResult(partFile, finalTotal, startBytes)
    }

    private suspend fun copyWithProgress(
        input: java.io.InputStream,
        output: FileOutputStream,
        startBytes: Long,
        totalBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ): Long {
        var downloaded = startBytes
        var lastEmitAt = 0L
        var lastPct = -1
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            downloaded += read
            val now = System.currentTimeMillis()
            val pct = percentOf(downloaded, totalBytes)
            if (pct != lastPct && now - lastEmitAt >= PROGRESS_MIN_INTERVAL_MS) {
                lastEmitAt = now
                lastPct = pct
                onProgress(downloaded, totalBytes)
            }
        }
        output.flush()
        return downloaded
    }

    private fun resolvePartialTotal(
        connection: HttpURLConnection,
        existing: Long,
        expectedSize: Long,
    ): Long {
        val fromRange = parseContentRangeTotal(connection.getHeaderField(HEADER_CONTENT_RANGE))
        val length = connection.contentLengthLong
        return when {
            fromRange > 0L -> fromRange
            length > 0L -> existing + length
            else -> expectedSize
        }
    }

    private fun resolveFullTotal(connection: HttpURLConnection, expectedSize: Long): Long {
        val length = connection.contentLengthLong
        return if (length > 0L) length else expectedSize
    }

    companion object {
        private const val TAG = "MediaDownloader"
        private const val USER_AGENT = "LunaAlbum/1.0"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_MIN_INTERVAL_MS = 120L
        private const val HEADER_RANGE = "Range"
        private const val HEADER_CONTENT_RANGE = "Content-Range"
        private const val HTTP_OK = 200
        private const val HTTP_PARTIAL = 206
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_NOT_FOUND = 404
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private const val HUNDRED = 100L
        private const val MAX_PERCENT = 100

        /** Parses total byte count from `Content-Range: bytes start-end/total`. */
        internal fun parseContentRangeTotal(header: String?): Long {
            val slash = header?.substringAfter('/', "")?.trim().orEmpty()
            return slash.toLongOrNull() ?: -1L
        }

        internal fun percentOf(downloaded: Long, total: Long): Int {
            if (total <= 0L) return 0
            return ((downloaded * HUNDRED) / total).toInt().coerceIn(0, MAX_PERCENT)
        }

        private fun defaultConnection(url: String): HttpURLConnection =
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
            }
    }
}
