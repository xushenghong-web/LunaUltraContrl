// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.media

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.xsh.lunaalbum.core.di.SettingsStore
import com.xsh.lunaalbum.core.log.L
import java.io.File
import java.io.IOException

/**
 * Atomic MediaStore publisher for downloaded camera media (FR-008 / FR-017).
 *
 * Writes into a pending entry (`IS_PENDING = 1`), copies bytes from the staging
 * `.part` file, then flips `IS_PENDING = 0` so the system gallery picks it up
 * only when intact. Any failure removes the pending row so no corrupt entry
 * leaks into the gallery.
 */
class MediaStoreArchiver(
    private val resolver: ContentResolver,
) {

    /**
     * Publishes [sourceFile] under the user's configured [pathPreset] with
     * [displayName]. Returns the inserted MediaStore [Uri].
     */
    fun publish(
        sourceFile: File,
        displayName: String,
        kind: MediaKind,
        pathPreset: String,
    ): Uri {
        val target = resolveTarget(kind, pathPreset)
        val mime = mimeTypeOf(displayName, kind)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, target.relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, PENDING_ON)
        }
        val uri = resolver.insert(target.collection, values)
            ?: throw IOException("MediaStore insert returned null for $displayName")
        writeAndFinalize(uri, sourceFile, displayName, target.relativePath)
        L.i(TAG, "published $displayName -> ${target.relativePath} ($uri)")
        return uri
    }

    private fun writeAndFinalize(
        uri: Uri,
        sourceFile: File,
        displayName: String,
        relativePath: String,
    ) {
        val failure: IOException? = try {
            val stream = resolver.openOutputStream(uri)
                ?: throw IOException("MediaStore openOutputStream returned null for $uri")
            stream.use { output ->
                sourceFile.inputStream().use { input ->
                    input.copyTo(output, BUFFER_BYTES)
                }
                output.flush()
            }
            val finalizeValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, PENDING_OFF)
            }
            resolver.update(uri, finalizeValues, null, null)
            null
        } catch (error: IOException) {
            error
        } catch (error: SecurityException) {
            IOException("MediaStore write permission error for $displayName", error)
        } catch (error: IllegalArgumentException) {
            IOException("MediaStore rejected target $relativePath for $displayName", error)
        }
        if (failure != null) {
            cleanupPending(uri)
            throw failure
        }
    }

    private fun cleanupPending(uri: Uri) {
        try {
            resolver.delete(uri, null, null)
        } catch (error: SecurityException) {
            L.w(TAG, "cleanup pending uri failed: ${error.message}")
        } catch (error: IllegalArgumentException) {
            L.w(TAG, "cleanup pending uri failed: ${error.message}")
        }
    }

    private data class StoreTarget(
        val collection: Uri,
        val relativePath: String,
    )

    companion object {
        private const val TAG = "MediaStoreArchiver"
        private const val DCIM_SUBDIR = "Insta360Download"
        private const val SUBDIR = "LunaAlbum"
        private const val BUFFER_BYTES = 64 * 1024
        private const val PENDING_ON = 1
        private const val PENDING_OFF = 0

        /**
         * Maps FR-017 path preset + media kind to a scoped-storage-legal
         * MediaStore collection and relative path:
         * - DCIM/Insta360Download: photos → Images, videos → Video (both visible in gallery)
         * - Movies/LunaAlbum: videos → Video/Movies; photos → Downloads (Android 10+
         *   forbids Images under Movies/, matching FR-017 "仅视频进系统相册")
         * - Download/LunaAlbum: all → Downloads (not shown in gallery)
         */
        private fun resolveTarget(kind: MediaKind, pathPreset: String): StoreTarget = when (pathPreset) {
            SettingsStore.PATH_MOVIES -> when (kind) {
                MediaKind.VIDEO -> StoreTarget(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    "${Environment.DIRECTORY_MOVIES}/$SUBDIR",
                )
                MediaKind.PHOTO, MediaKind.FILE -> StoreTarget(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${Environment.DIRECTORY_DOWNLOADS}/$SUBDIR",
                )
            }
            SettingsStore.PATH_DOWNLOAD -> StoreTarget(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${Environment.DIRECTORY_DOWNLOADS}/$SUBDIR",
            )
            else -> when (kind) {
                MediaKind.VIDEO -> StoreTarget(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    "${Environment.DIRECTORY_DCIM}/$DCIM_SUBDIR",
                )
                MediaKind.PHOTO -> StoreTarget(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    "${Environment.DIRECTORY_DCIM}/$DCIM_SUBDIR",
                )
                MediaKind.FILE -> StoreTarget(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${Environment.DIRECTORY_DOWNLOADS}/$SUBDIR",
                )
            }
        }

        internal fun mimeTypeOf(displayName: String, kind: MediaKind): String {
            val ext = displayName.substringAfterLast('.', "").lowercase()
            return when {
                ext == "jpg" || ext == "jpeg" -> "image/jpeg"
                ext == "png" -> "image/png"
                ext == "mp4" || ext == "lrv" -> "video/mp4"
                kind == MediaKind.VIDEO -> "video/mp4"
                kind == MediaKind.PHOTO -> "image/jpeg"
                else -> "application/octet-stream"
            }
        }
    }
}
