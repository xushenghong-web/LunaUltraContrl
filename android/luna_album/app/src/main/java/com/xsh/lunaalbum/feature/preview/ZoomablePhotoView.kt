// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.preview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import com.xsh.lunaalbum.R
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.media.CameraFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Full-screen pinch-zoomable photo viewer (FR-011 P3).
 *
 * Shows the cached thumbnail immediately, then swaps in the full-resolution
 * local MediaStore photo or camera HTTP original. At 1x zoom, single-finger
 * horizontal swipes pass through unconsumed so the parent `HorizontalPager`
 * can swipe cleanly between items; once zoomed in (>1x), pan drags the photo
 * and double-tap toggles between 1x and 2.5x.
 */
@Composable
internal fun ZoomablePhotoView(
    file: CameraFile,
    localUri: Uri?,
    isMock: Boolean,
    placeholder: Bitmap?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var bitmap by remember(file.id, localUri) { mutableStateOf(placeholder) }
    var loading by remember(file.id, localUri) { mutableStateOf(!isMock) }
    var failed by remember(file.id, localUri) { mutableStateOf(false) }

    LaunchedEffect(file.id, localUri, isMock) {
        if (isMock) {
            bitmap = placeholder
            loading = false
            return@LaunchedEffect
        }
        loading = true
        failed = false
        val loaded = loadFullPhoto(context, file, localUri)
        if (loaded != null) {
            bitmap = loaded
        } else if (bitmap == null) {
            failed = true
        }
        loading = false
    }

    ZoomablePhotoCanvas(
        fileId = file.id,
        bitmap = bitmap,
        loading = loading,
        failed = failed,
        modifier = modifier,
    )
}

@Composable
private fun ZoomablePhotoCanvas(
    fileId: String,
    bitmap: Bitmap?,
    loading: Boolean,
    failed: Boolean,
    modifier: Modifier = Modifier,
) {
    var scale by remember(fileId) { mutableFloatStateOf(1f) }
    var offset by remember(fileId) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .pointerInput(fileId) {
                detectTapGestures(
                    onDoubleTap = {
                        scale = if (scale > 1f) 1f else DOUBLE_TAP_SCALE
                        if (scale == 1f) offset = Offset.Zero
                    },
                )
            }
            .pointerInput(fileId) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val multiTouch = event.changes.count { it.pressed } >= 2
                        if (multiTouch || scale > 1f) {
                            val nextScale = (scale * event.calculateZoom()).coerceIn(1f, MAX_SCALE)
                            scale = nextScale
                            offset = clampOffset(offset + event.calculatePan(), nextScale, containerSize)
                            if (multiTouch || nextScale > 1f) event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = fileId,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
            )
        } else if (failed) {
            Text(
                text = stringResource(R.string.preview_load_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (loading) CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
    }
}

private fun clampOffset(candidate: Offset, scale: Float, size: IntSize): Offset {
    if (scale <= 1f || size.width <= 0 || size.height <= 0) return Offset.Zero
    val maxX = (size.width * (scale - 1f)) / HALF
    val maxY = (size.height * (scale - 1f)) / HALF
    return Offset(
        x = candidate.x.coerceIn(-maxX, maxX),
        y = candidate.y.coerceIn(-maxY, maxY),
    )
}

private suspend fun loadFullPhoto(
    context: Context,
    file: CameraFile,
    localUri: Uri?,
): Bitmap? = withContext(Dispatchers.IO) {
    val bytes = readLocalPhotoBytes(context, localUri) ?: fetchCameraPhotoBytes(file)
    if (bytes == null) return@withContext null
    decodeBoundedBitmap(bytes, MAX_PHOTO_EDGE_PX)
}

private fun readLocalPhotoBytes(context: Context, uri: Uri?): ByteArray? {
    if (uri == null) return null
    return try {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    } catch (error: IOException) {
        L.w(TAG, "local photo read failed: ${error.message}")
        null
    } catch (error: SecurityException) {
        L.w(TAG, "local photo permission denied: ${error.message}")
        null
    }
}

private fun fetchCameraPhotoBytes(file: CameraFile): ByteArray? {
    var connection: HttpURLConnection? = null
    return try {
        connection = (URL(file.httpUrl()).openConnection() as HttpURLConnection).apply {
            connectTimeout = HTTP_TIMEOUT_MS
            readTimeout = HTTP_TIMEOUT_MS
            setRequestProperty("User-Agent", USER_AGENT)
        }
        if (connection.responseCode != HTTP_OK) return null
        connection.inputStream.use { it.readBytes() }
    } catch (error: CancellationException) {
        throw error
    } catch (error: IOException) {
        L.w(TAG, "camera photo fetch failed for ${file.id}: ${error.message}")
        null
    } finally {
        connection?.disconnect()
    }
}

private fun decodeBoundedBitmap(bytes: ByteArray, maxEdge: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (longest / sample > maxEdge) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

private const val TAG = "ZoomablePhoto"
private const val HALF = 2f
private const val DOUBLE_TAP_SCALE = 2.5f
private const val MAX_SCALE = 5f
private const val MAX_PHOTO_EDGE_PX = 2560
private const val HTTP_TIMEOUT_MS = 12_000
private const val HTTP_OK = 200
private const val USER_AGENT = "LunaAlbum/1.0"
