// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.preview

import android.graphics.Bitmap
import android.net.Uri
import com.xsh.lunaalbum.core.media.CameraFile

/** Stream source indicator shown in P3 top-left pill (R1.4). */
internal enum class VideoStreamKind { LOCAL, PROXY_720P, CAMERA_RAW }

/** Callbacks & loaders for [PreviewScreen] (FR-011 P3). */
data class PreviewCallbacks(
    val peekThumb: (String) -> Bitmap?,
    val loadThumb: suspend (CameraFile) -> Bitmap?,
    val resolveLocalUri: suspend (CameraFile) -> Uri?,
    val onBack: () -> Unit,
    val onDownload: (CameraFile) -> Unit,
    val onDelete: (CameraFile) -> Unit,
)
