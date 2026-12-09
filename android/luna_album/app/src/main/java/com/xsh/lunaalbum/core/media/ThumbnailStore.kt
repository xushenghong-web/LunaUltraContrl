// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.xsh.lunaalbum.core.device.CameraGateway
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.protocol.Nv12Thumbnail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Two-level (memory LRU + disk JPEG) thumbnail loader (FR-006).
 *
 * Strategy agreed in R1.3:
 * 1. Memory LRU hit -> instant.
 * 2. Disk cache hit (`cacheDir/thumbs/<safeName>.jpg`) -> instant even while downloads run.
 * 3. Cache miss while a download is active -> paused (returns null; caller retries once idle).
 * 4. Primary fetch: UCD2 cmd 11 (`extra_type=2`, BT.709 NV12 decoded with stride downsampling).
 * 5. Fallback for photos: HTTP GET + sampled decode; videos fall back to placeholder icon.
 */
class ThumbnailStore(
    context: Context,
    private val gateway: CameraGateway,
    private val isDownloadBusy: () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    private val cacheDir: File = File(context.cacheDir, CACHE_DIR_NAME)
    private val memory = object : LruCache<String, Bitmap>(MEM_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / BYTES_PER_KB).coerceAtLeast(1)
    }
    private val gate = Semaphore(MAX_CONCURRENT)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /** Instant synchronous check for memory cache (safe on main thread). */
    fun peekMemory(fileId: String): Bitmap? = memory.get(fileId)

    /**
     * Loads the thumbnail for [file], hitting memory -> disk -> camera cmd 11
     * (and HTTP photo fallback). Returns null if paused during active downloads
     * or if retrieval fails.
     */
    suspend fun load(file: CameraFile): Bitmap? {
        val cached = memory.get(file.id) ?: readDisk(file.id)?.also { memory.put(file.id, it) }
        return when {
            cached != null -> cached
            isDownloadBusy() || !inFlight.add(file.id) -> null
            else -> try {
                gate.withPermit {
                    if (isDownloadBusy()) {
                        null
                    } else {
                        (fetchFromCamera(file) ?: fetchPhotoHttpFallback(file))?.also { bmp ->
                            memory.put(file.id, bmp)
                            writeDisk(file.id, bmp)
                        }
                    }
                }
            } finally {
                inFlight.remove(file.id)
            }
        }
    }

    private suspend fun fetchFromCamera(file: CameraFile): Bitmap? {
        val raw = gateway.fileThumbnail(file.uri).getOrElse { error ->
            L.d(TAG, "cmd 11 thumb skipped for ${file.id}: ${error.message}")
            null
        }
        val decoded = raw?.let { bytes ->
            Nv12Thumbnail.decode(bytes, maxEdge = MAX_EDGE_PX).also { result ->
                if (result == null) L.w(TAG, "cmd 11 NV12 decode failed for ${file.id} (${bytes.size}B)")
            }
        }
        return decoded?.let { Bitmap.createBitmap(it.argb, it.width, it.height, Bitmap.Config.ARGB_8888) }
    }

    private suspend fun fetchPhotoHttpFallback(file: CameraFile): Bitmap? {
        if (file.kind != MediaKind.PHOTO) return null
        return withContext(io) {
            val normalized = if (file.uri.startsWith('/')) file.uri else "/${file.uri}"
            val url = "http://$CAMERA_HOST$normalized"
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = HTTP_TIMEOUT_MS
                    readTimeout = HTTP_TIMEOUT_MS
                    setRequestProperty("User-Agent", USER_AGENT)
                }
                if (connection.responseCode != HTTP_OK) return@withContext null
                val bytes = connection.inputStream.use { it.readBytes() }
                decodeSampled(bytes, MAX_EDGE_PX)
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                L.d(TAG, "HTTP photo thumb fallback failed for ${file.id}: ${error.message}")
                null
            } finally {
                connection?.disconnect()
            }
        }
    }

    private suspend fun readDisk(fileId: String): Bitmap? = withContext(io) {
        val target = cacheFile(fileId)
        if (!target.isFile || target.length() == 0L) return@withContext null
        BitmapFactory.decodeFile(target.absolutePath)
    }

    private suspend fun writeDisk(fileId: String, bitmap: Bitmap) = withContext(io) {
        try {
            cacheDir.mkdirs()
            val target = cacheFile(fileId)
            val tmp = File(cacheDir, "${target.name}.tmp")
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            }
            tmp.renameTo(target)
        } catch (error: IOException) {
            L.w(TAG, "thumb disk cache write failed for $fileId: ${error.message}")
        }
    }

    private fun cacheFile(fileId: String): File {
        val safe = fileId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(cacheDir, "$safe.jpg")
    }

    private fun decodeSampled(bytes: ByteArray, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / sample > maxEdge * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private companion object {
        const val TAG = "ThumbnailStore"
        const val CACHE_DIR_NAME = "thumbs"
        const val CAMERA_HOST = "192.168.42.1"
        const val USER_AGENT = "LunaAlbum/1.0"
        const val HTTP_TIMEOUT_MS = 8_000
        const val HTTP_OK = 200
        const val MAX_EDGE_PX = 420
        const val JPEG_QUALITY = 85
        const val MAX_CONCURRENT = 2
        const val BYTES_PER_KB = 1024
        const val MEM_CACHE_KB = 16 * 1024 // 16 MB in-memory LRU
    }
}
