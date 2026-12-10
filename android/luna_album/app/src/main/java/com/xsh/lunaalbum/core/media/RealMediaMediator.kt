// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import com.xsh.lunaalbum.core.device.AppPhase
import com.xsh.lunaalbum.core.device.CameraGateway
import com.xsh.lunaalbum.core.di.SettingsStore
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.util.suspendRunCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

/**
 * Real media layer: cmd 38 catalog (with nginx fallback, FR-004), MediaStore
 * download-state & local-URI resolution (FR-014/FR-011), two-level thumbnail
 * cache (FR-006), and single-line resumable HTTP downloads (FR-007/008/009/010).
 */
class RealMediaMediator(
    context: Context,
    private val gateway: CameraGateway,
    private val settingsStore: SettingsStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : MediaMediator {

    private val resolver: ContentResolver = context.contentResolver
    private val downloader: MediaDownloader = MediaDownloader(io)
    private val archiver: MediaStoreArchiver = MediaStoreArchiver(resolver)
    private val stagingDir: File = File(context.filesDir, STAGING_DIR_NAME)
    private val mutableCatalog = MutableStateFlow(MediaCatalogState(state = ListState.LOADING))
    override val catalog: StateFlow<MediaCatalogState> = mutableCatalog.asStateFlow()

    private val mutableTransfers = MutableStateFlow(TransfersState())
    override val transfers: StateFlow<TransfersState> = mutableTransfers.asStateFlow()

    private val mutableNotices = MutableSharedFlow<MediaNotice>(extraBufferCapacity = 8)
    override val notices: SharedFlow<MediaNotice> = mutableNotices

    private val thumbnailStore = ThumbnailStore(
        context = context,
        gateway = gateway,
        isDownloadBusy = { mutableTransfers.value.isDownloading },
        io = io,
    )

    private val queueLock = Any()
    private val pendingQueue = ArrayDeque<QueuedDownload>()
    private val queuedIds = LinkedHashSet<String>()
    private val batchGen = AtomicLong(0L)
    private var batchTotal = 0
    private var batchCompleted = 0
    private var activeFileId: String? = null
    private var activeFilePct = 0
    private var workerJob: Job? = null
    private var dismissJob: Job? = null
    private var refreshJob: Job? = null

    @Volatile
    private var sdCard = false

    override fun refresh() {
        refreshJob?.cancel()
        mutableCatalog.value = MediaCatalogState(state = ListState.LOADING)
        refreshJob = scope.launch(io) {
            val outcome = suspendRunCatching { gateway.fileList() }.getOrNull()
                ?: suspendRunCatching { fetchIndex() }
            outcome.onSuccess { files ->
                val resolved = resolveDownloadStates(files)
                val downloadedCount = resolved.count { it.status == DownloadStatus.Downloaded }
                L.i(TAG, "catalog: ${resolved.size} files ($downloadedCount downloaded)")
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

    override fun clear() {
        refreshJob?.cancel()
        refreshJob = null
        mutableCatalog.value = MediaCatalogState(state = ListState.EMPTY, files = emptyList())
    }

    override fun setLocation(sd: Boolean) {
        sdCard = sd
        L.i(TAG, "setLocation(sd=$sd)")
        refresh()
    }

    /**
     * R1.3 queuing contract: queued files keep their normal arrow badge until
     * it is actually their turn; the single-line bottom bar switches item-by-item.
     */
    override fun enqueueDownloads(files: List<CameraFile>, preferRaw: Boolean) {
        if (files.isEmpty()) return
        val addedCount = synchronized(queueLock) {
            val workerActive = workerJob?.isActive == true
            val incoming = files.filter { it.id !in queuedIds }
            if (incoming.isEmpty()) return@synchronized 0
            dismissJob?.cancel()
            batchGen.incrementAndGet()
            if (!workerActive) {
                batchTotal = 0
                batchCompleted = 0
            }
            incoming.forEach { file ->
                queuedIds.add(file.id)
                pendingQueue.addLast(QueuedDownload(file, preferRaw))
            }
            batchTotal += incoming.size
            incoming.size
        }
        if (addedCount == 0) return
        L.i(TAG, "enqueued $addedCount download(s), preferRaw=$preferRaw, batchTotal=$batchTotal")
        ensureWorkerRunning()
    }

    override fun deleteFiles(files: List<CameraFile>) {
        // Stage 5: cmd 12 DELETE_FILES, field 1 = full URI (FR-012).
        L.w(TAG, "deleteFiles(${files.size}) — real delete lands in Stage 5")
    }

    override fun peekThumbnail(fileId: String): Bitmap? = thumbnailStore.peekMemory(fileId)

    override suspend fun loadThumbnail(file: CameraFile): Bitmap? = thumbnailStore.load(file)

    override suspend fun resolveLocalMediaUri(file: CameraFile): Uri? = withContext(io) {
        val collections = when (file.kind) {
            MediaKind.PHOTO -> listOf(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Files.getContentUri("external"),
            )
            MediaKind.VIDEO -> listOf(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Files.getContentUri("external"),
            )
            MediaKind.FILE -> listOf(MediaStore.Files.getContentUri("external"))
        }
        collections.firstNotNullOfOrNull { queryLocalUri(it, file) }
    }

    private fun queryLocalUri(collection: Uri, file: CameraFile): Uri? {
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE)
        var resolved: Uri? = null
        resolver.query(collection, projection, selection, arrayOf(file.id), null)?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val sizeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            while (cursor.moveToNext()) {
                val size = cursor.getLong(sizeIdx)
                if (file.sizeBytes <= 0L || withinTolerance(file.sizeBytes, size)) {
                    resolved = ContentUris.withAppendedId(collection, cursor.getLong(idIdx))
                    break
                }
            }
        }
        return resolved
    }

    // ---- download worker -----------------------------------------------------

    private fun ensureWorkerRunning() {
        synchronized(queueLock) {
            if (workerJob?.isActive == true) return
            workerJob = scope.launch(io) { processDownloadQueue() }
        }
    }

    private suspend fun processDownloadQueue() {
        var succeeded = 0
        var failed = 0
        var lastError = ""
        while (true) {
            val (next, slotLabel) = synchronized(queueLock) {
                val item = pendingQueue.removeFirstOrNull() ?: return@synchronized (null to "")
                val idx = (batchCompleted + 1).coerceAtMost(batchTotal)
                item to "$idx/$batchTotal"
            }
            if (next == null) break
            val outcome = downloadAndPublish(next, slotLabel)
            synchronized(queueLock) {
                queuedIds.remove(next.file.id)
                batchCompleted += 1
                activeFileId = null
                activeFilePct = 0
            }
            if (outcome == null) {
                succeeded += 1
            } else {
                failed += 1
                lastError = outcome
            }
        }
        finishBatch(succeeded, failed, lastError)
    }

    private fun finishBatch(succeeded: Int, failed: Int, lastError: String) {
        val total = synchronized(queueLock) { batchTotal }
        if (failed > 0) {
            mutableTransfers.value = TransfersState(
                active = true,
                countLabel = "$succeeded/$total",
                currentName = lastError.ifEmpty { LABEL_FAILED },
                statusLabel = "$LABEL_FAILED $failed",
                pct = PERCENT_DONE,
                hasFailure = true,
                isDownloading = false,
            )
            mutableNotices.tryEmit(MediaNotice.DownloadFailed(lastError))
            return
        }
        if (succeeded > 0) {
            val gen = batchGen.get()
            mutableTransfers.value = TransfersState(
                active = true,
                countLabel = "$total/$total",
                currentName = LABEL_ALL_DONE,
                statusLabel = LABEL_DONE,
                pct = PERCENT_DONE,
                hasFailure = false,
                isDownloading = false,
            )
            mutableNotices.tryEmit(MediaNotice.SavedToGallery)
            dismissJob = scope.launch {
                delay(AUTO_DISMISS_MS)
                if (batchGen.get() == gen && !mutableTransfers.value.isDownloading) {
                    mutableTransfers.value = TransfersState()
                }
            }
        }
    }

    /** Returns null on success or a short user-visible failure reason. */
    private suspend fun downloadAndPublish(task: QueuedDownload, slotLabel: String): String? {
        val file = task.file
        activeFileId = file.id
        activeFilePct = 0
        updateActiveProgress(file.id, file.id, slotLabel, 0, "0%")
        var attempt = 0
        var terminalError: String? = null
        var done = false
        while (!done) {
            try {
                val (result, displayName) = fetchWithStrategy(file, task.preferRaw, slotLabel)
                archiver.publish(result.file, displayName, file.kind, settingsStore.downloadPath)
                result.file.delete()
                updateCatalogStatus(file.id, DownloadStatus.Downloaded)
                L.i(TAG, "download complete: $displayName (${result.totalBytes}B)")
                done = true
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                attempt += 1
                val waitReconnect = shouldWaitForReconnect(error)
                L.w(TAG, "download error ${file.id} (attempt=$attempt, reconnect=$waitReconnect): ${error.message}")
                when {
                    waitReconnect -> {
                        updateActiveProgress(file.id, file.id, slotLabel, activeFilePct, LABEL_RECONNECTING)
                        gateway.phase.first { it == AppPhase.Connected }
                    }
                    attempt <= MAX_RETRY_ATTEMPTS -> delay(RETRY_DELAY_MS)
                    else -> {
                        updateCatalogStatus(file.id, DownloadStatus.Undownloaded)
                        terminalError = error.message ?: "IO error"
                        done = true
                    }
                }
            }
        }
        return terminalError
    }

    private suspend fun fetchWithStrategy(
        file: CameraFile,
        preferRaw: Boolean,
        slotLabel: String,
    ): Pair<DownloadResult, String> {
        val proxyUri = if (!preferRaw) file.proxyUri() else null
        if (proxyUri != null) {
            try {
                val proxyName = proxyUri.substringAfterLast('/')
                val result = downloadSingle(file.id, proxyUri, proxyName, UNKNOWN_SIZE, slotLabel)
                return result to proxyName
            } catch (error: HttpStatusException) {
                if (error.statusCode != MediaDownloader.HTTP_NOT_FOUND) throw error
                L.i(TAG, "proxy not found for ${file.id}, falling back to raw")
            }
        }
        val rawName = file.uri.substringAfterLast('/').ifEmpty { file.id }
        val result = downloadSingle(file.id, file.uri, rawName, file.sizeBytes, slotLabel)
        return result to rawName
    }

    private suspend fun downloadSingle(
        fileId: String,
        cameraUri: String,
        targetName: String,
        expectedSize: Long,
        slotLabel: String,
    ): DownloadResult {
        val normalizedPath = if (cameraUri.startsWith('/')) cameraUri else "/$cameraUri"
        val url = "http://$CAMERA_HOST$normalizedPath"
        val partFile = File(stagingDir, "$targetName.part")
        L.i(TAG, "downloading $url -> ${partFile.name} (expected=${expectedSize}B)")
        return downloader.download(url, partFile, expectedSize) { downloaded, total ->
            val pct = MediaDownloader.percentOf(downloaded, total).coerceAtMost(PERCENT_IN_FLIGHT_MAX)
            activeFilePct = pct
            updateActiveProgress(fileId, targetName, slotLabel, pct, "$pct%")
        }
    }

    private fun shouldWaitForReconnect(error: IOException): Boolean {
        if (error is HttpStatusException && error.statusCode == MediaDownloader.HTTP_NOT_FOUND) {
            return false
        }
        return gateway.phase.value != AppPhase.Connected
    }

    // ---- state updates -------------------------------------------------------

    private fun updateActiveProgress(
        fileId: String,
        displayName: String,
        slotLabel: String,
        pct: Int,
        statusLabel: String,
    ) {
        updateCatalogStatus(fileId, DownloadStatus.Downloading(pct))
        mutableTransfers.value = TransfersState(
            active = true,
            countLabel = slotLabel,
            currentName = displayName,
            statusLabel = statusLabel,
            pct = pct,
            hasFailure = false,
            isDownloading = true,
        )
    }

    private fun updateCatalogStatus(fileId: String, status: DownloadStatus) {
        mutableCatalog.value = mutableCatalog.value.let { state ->
            state.copy(
                files = state.files.map { file ->
                    if (file.id == fileId) file.copy(status = status) else file
                },
            )
        }
    }

    // ---- catalog & MediaStore queries ---------------------------------------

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
            NginxIndexParser.parse(html, url.trimEnd('/'))
        } finally {
            connection.disconnect()
        }
    }

    private fun resolveDownloadStates(files: List<CameraFile>): List<CameraFile> {
        val byName = queryMediaSizes(files.map { it.id })
        val runningId = activeFileId
        val runningPct = activeFilePct
        return files.map { file ->
            val stored = byName[file.id]
            when {
                file.id == runningId -> file.copy(status = DownloadStatus.Downloading(runningPct))
                stored != null && withinTolerance(file.sizeBytes, stored) ->
                    file.copy(status = DownloadStatus.Downloaded)
                else -> file
            }
        }
    }

    private fun queryMediaSizes(names: List<String>): Map<String, Long> {
        if (names.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, Long>()
        val collections = listOf(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Files.getContentUri("external"),
        )
        names.chunked(MEDIA_QUERY_CHUNK).forEach { chunk ->
            val placeholders = List(chunk.size) { "?" }.joinToString(",")
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} IN ($placeholders) " +
                "AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
            val args = chunk.toTypedArray()
            collections.forEach { collection ->
                collectCollectionSizes(collection, selection, args, result)
            }
        }
        return result
    }

    private fun collectCollectionSizes(
        collection: Uri,
        selection: String,
        args: Array<String>,
        out: MutableMap<String, Long>,
    ) {
        val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE)
        resolver.query(collection, projection, selection, args, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIndex) ?: continue
                val size = cursor.getLong(sizeIndex)
                if (size > 0L) out[name] = size
            }
        }
    }

    private fun withinTolerance(expected: Long, stored: Long): Boolean {
        if (expected <= 0 || stored <= 0) return false
        val diff = kotlin.math.abs(expected - stored)
        return diff * HUNDRED_PCT <= expected * SIZE_TOLERANCE_PCT
    }

    private data class QueuedDownload(
        val file: CameraFile,
        val preferRaw: Boolean,
    )

    private companion object {
        const val TAG = "RealMedia"
        const val CAMERA_HOST = "192.168.42.1"
        const val INTERNAL_PATH = "/storage_internal/DCIM/Camera01"
        const val SD_PATH = "/storage_sd/DCIM/Camera01"
        const val STAGING_DIR_NAME = "downloads"
        const val USER_AGENT = "LunaAlbum/1.0"
        const val HTTP_TIMEOUT_MS = 10_000L
        const val HTTP_OK = 200
        const val UNKNOWN_SIZE = -1L
        const val PERCENT_IN_FLIGHT_MAX = 99
        const val PERCENT_DONE = 100
        const val MAX_RETRY_ATTEMPTS = 2
        const val RETRY_DELAY_MS = 1_000L
        const val AUTO_DISMISS_MS = 2_000L
        const val SIZE_TOLERANCE_PCT = 3L
        const val HUNDRED_PCT = 100L
        const val MEDIA_QUERY_CHUNK = 200
        const val LABEL_DONE = "完成"
        const val LABEL_ALL_DONE = "全部传输完成"
        const val LABEL_FAILED = "失败"
        const val LABEL_RECONNECTING = "重连中"
    }
}
