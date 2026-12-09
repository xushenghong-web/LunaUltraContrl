// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.album

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xsh.lunaalbum.core.media.CameraFile
import com.xsh.lunaalbum.core.media.DownloadStatus
import com.xsh.lunaalbum.core.media.MediaKind
import com.xsh.lunaalbum.core.media.TransfersState
import com.xsh.lunaalbum.core.ui.TestTags
import com.xsh.lunaalbum.core.ui.theme.Error
import com.xsh.lunaalbum.core.ui.theme.OnSuccess
import com.xsh.lunaalbum.core.ui.theme.Primary
import com.xsh.lunaalbum.core.ui.theme.Success

/**
 * UI-SPEC tile (R1.3/R1.4): cropped thumbnail bitmap (hides placeholder icon
 * once loaded) + bottom scrim + duration badge + green-ring download badge +
 * selection check + caption line.
 */
@Composable
internal fun MediaTile(
    file: CameraFile,
    selected: Boolean,
    selectMode: Boolean,
    isDownloadBusy: Boolean,
    peekThumb: (String) -> Bitmap?,
    loadThumb: suspend (CameraFile) -> Bitmap?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentLoadThumb by rememberUpdatedState(loadThumb)
    var thumb by remember(file.id) { mutableStateOf(peekThumb(file.id)) }
    // Re-attempt thumbnail fetch when a download finishes (download-pause policy, R1.3).
    LaunchedEffect(file.id, isDownloadBusy) {
        if (thumb == null) {
            thumb = currentLoadThumb(file)
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
            .clickable(onClick = onClick)
            .testTag(TestTags.tile(file.id)),
    ) {
        Column {
            TileThumbBox(file = file, thumb = thumb, selected = selected, selectMode = selectMode)
            Text(
                text = file.caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 6.dp)
                    .testTag(TestTags.tileCaption(file.id)),
            )
        }
    }
}

@Composable
private fun TileThumbBox(
    file: CameraFile,
    thumb: Bitmap?,
    selected: Boolean,
    selectMode: Boolean,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(RATIO_SQUARE)
            .background(THUMB_BG),
        contentAlignment = Alignment.Center,
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb.asImageBitmap(),
                contentDescription = file.id,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, SCRIM_BOTTOM))),
            )
        } else {
            KindIcon(kind = file.kind)
        }
        if (file.duration.isNotEmpty()) {
            DurationBadge(file.duration, TestTags.tileDuration(file.id), Modifier.align(Alignment.BottomEnd))
        }
        DownloadBadge(file.status, TestTags.tileDl(file.id), Modifier.align(Alignment.TopEnd))
        if (selectMode) {
            SelectionCheck(selected, TestTags.tileCheck(file.id), Modifier.align(Alignment.TopStart))
        }
    }
}

/** Placeholder shown only while thumbnail is absent/loading (FR-006). */
@Composable
private fun KindIcon(kind: MediaKind, modifier: Modifier = Modifier) {
    val tint = Primary
    Canvas(modifier.size(30.dp)) {
        val stroke = Stroke(width = ICON_STROKE_DP.toPx())
        when (kind) {
            MediaKind.VIDEO -> {
                drawCircle(color = tint.copy(alpha = VIDEO_ICON_BG_ALPHA), radius = size.minDimension / 2)
                val triangle = Path().apply {
                    moveTo(size.width * 0.42f, size.height * 0.34f)
                    lineTo(size.width * 0.65f, size.height * 0.5f)
                    lineTo(size.width * 0.42f, size.height * 0.66f)
                    close()
                }
                drawPath(triangle, color = tint)
            }
            MediaKind.PHOTO -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(x = size.width * 0.1f, y = size.height * 0.19f),
                    size = Size(size.width * 0.8f, size.height * 0.62f),
                    style = stroke,
                )
                drawCircle(
                    color = tint,
                    radius = size.width * 0.075f,
                    center = Offset(x = size.width * 0.33f, y = size.height * 0.4f),
                )
                val mountain = Path().apply {
                    moveTo(size.width * 0.19f, size.height * 0.69f)
                    lineTo(size.width * 0.4f, size.height * 0.48f)
                    lineTo(size.width * 0.54f, size.height * 0.62f)
                    lineTo(size.width * 0.65f, size.height * 0.52f)
                    lineTo(size.width * 0.81f, size.height * 0.69f)
                }
                drawPath(mountain, color = tint, style = stroke)
            }
            MediaKind.FILE -> drawCircle(color = tint, radius = size.minDimension / 4)
        }
    }
}

@Composable
private fun DurationBadge(text: String, tag: String, modifier: Modifier = Modifier) {
    Surface(
        color = BADGE_BG,
        shape = RoundedCornerShape(4.dp),
        modifier = modifier
            .padding(6.dp)
            .testTag(tag),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 5.dp, end = 5.dp, top = 1.dp, bottom = 1.dp),
        )
    }
}

/**
 * UI-SPEC tile_dl (R1.3 FR-014):
 * - Undownloaded / queued: dark circle + white down-arrow
 * - Downloading (active item only): keeps white down-arrow + green (#22C55E) outer progress ring
 * - Downloaded: solid green (#22C55E) circle + dark checkmark
 */
@Composable
private fun DownloadBadge(status: DownloadStatus, tag: String, modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier
            .padding(5.dp)
            .size(22.dp)
            .testTag(tag),
    ) {
        val radius = size.minDimension / 2f
        val ringInset = 1.5.dp.toPx()
        val ringSize = Size(size.width - ringInset * 2f, size.height - ringInset * 2f)
        val ringTopLeft = Offset(ringInset, ringInset)
        when (status) {
            DownloadStatus.Undownloaded -> {
                drawCircle(color = BADGE_BG, radius = radius - 1.dp.toPx())
                drawDownArrow(strokePx = 1.9.dp.toPx())
            }
            is DownloadStatus.Downloading -> {
                val pct = status.pct.coerceIn(0, 100) / HUNDRED_F
                drawCircle(color = BADGE_BG_STRONG, radius = radius - 1.dp.toPx())
                drawArc(
                    color = RING_TRACK,
                    startAngle = ARC_START,
                    sweepAngle = FULL_SWEEP,
                    useCenter = false,
                    topLeft = ringTopLeft,
                    size = ringSize,
                    style = Stroke(width = 2.4.dp.toPx()),
                )
                drawArc(
                    color = Success,
                    startAngle = ARC_START,
                    sweepAngle = FULL_SWEEP * pct,
                    useCenter = false,
                    topLeft = ringTopLeft,
                    size = ringSize,
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
                )
                drawDownArrow(strokePx = 1.8.dp.toPx())
            }
            DownloadStatus.Downloaded -> {
                drawCircle(color = Success, radius = radius - 1.dp.toPx())
                val check = Path().apply {
                    moveTo(size.width * 0.30f, size.height * 0.52f)
                    lineTo(size.width * 0.44f, size.height * 0.66f)
                    lineTo(size.width * 0.70f, size.height * 0.37f)
                }
                drawPath(check, color = OnSuccess, style = Stroke(width = 2.3.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDownArrow(strokePx: Float) {
    val arrow = Path().apply {
        moveTo(size.width * ARROW_CENTER_X, size.height * ARROW_TOP_Y)
        lineTo(size.width * ARROW_CENTER_X, size.height * ARROW_SHAFT_END_Y)
        moveTo(size.width * ARROW_LEFT_X, size.height * ARROW_WING_Y)
        lineTo(size.width * ARROW_CENTER_X, size.height * ARROW_TIP_Y)
        lineTo(size.width * ARROW_RIGHT_X, size.height * ARROW_WING_Y)
    }
    drawPath(arrow, color = Color.White, style = Stroke(width = strokePx, cap = StrokeCap.Round))
}

@Composable
private fun SelectionCheck(selected: Boolean, tag: String, modifier: Modifier = Modifier) {
    val ring = if (selected) Primary else CHECK_RING_IDLE
    Canvas(
        modifier = modifier
            .padding(6.dp)
            .size(18.dp)
            .testTag(tag),
    ) {
        if (selected) {
            drawCircle(color = ring, radius = size.minDimension / 2)
            val check = Path().apply {
                moveTo(size.width * 0.28f, size.height * 0.52f)
                lineTo(size.width * 0.44f, size.height * 0.67f)
                lineTo(size.width * 0.72f, size.height * 0.36f)
            }
            drawPath(check, color = ON_PRIMARY, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round))
        } else {
            drawCircle(color = CHECK_BG, radius = size.minDimension / 2 - 1.dp.toPx())
            drawCircle(
                color = ring,
                radius = size.minDimension / 2 - 1.dp.toPx(),
                style = Stroke(width = 2.dp.toPx()),
            )
        }
    }
}

/**
 * UI-SPEC transfer_panel (R1.3 FR-007): strictly single-line relay bar that
 * switches to the active file instead of stacking rows per queued item.
 */
@Composable
internal fun TransferPanel(state: TransfersState, modifier: Modifier = Modifier) {
    if (!state.active) return
    val accent = if (state.hasFailure) Error else Success
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .testTag(TestTags.TRANSFER_PANEL),
    ) {
        Text(
            text = state.countLabel,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
            ),
            color = accent,
            modifier = Modifier.testTag(TestTags.TP_COUNT),
        )
        Text(
            text = state.currentName,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(WEIGHT_FILL)
                .testTag(TestTags.TP_NAME),
        )
        Text(
            text = state.statusLabel,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
            ),
            color = accent,
            modifier = Modifier.testTag(TestTags.TP_STATUS),
        )
        ProgressBar(state.pct, accent, TestTags.TP_BAR)
    }
}

@Composable
private fun ProgressBar(pct: Int, color: Color, tag: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(width = 64.dp, height = 4.dp)
            .background(MaterialTheme.colorScheme.outline, RoundedCornerShape(2.dp))
            .testTag(tag),
    ) {
        Box(
            Modifier
                .fillMaxWidth(pct.coerceIn(0, 100) / HUNDRED_F)
                .height(4.dp)
                .background(color, RoundedCornerShape(2.dp)),
        )
    }
}

private const val WEIGHT_FILL = 1f
private const val RATIO_SQUARE = 1f
private const val HUNDRED_F = 100f
private const val VIDEO_ICON_BG_ALPHA = 0.16f
private const val FULL_SWEEP = 360f
private const val ARC_START = -90f
private const val ARROW_CENTER_X = 0.50f
private const val ARROW_TOP_Y = 0.30f
private const val ARROW_SHAFT_END_Y = 0.64f
private const val ARROW_LEFT_X = 0.36f
private const val ARROW_RIGHT_X = 0.64f
private const val ARROW_WING_Y = 0.51f
private const val ARROW_TIP_Y = 0.66f
private val ICON_STROKE_DP = 1.8.dp
private val THUMB_BG = Color(0xFF141C26)
private val SCRIM_BOTTOM = Color(0x8C060A0E)
private val BADGE_BG = Color(0x9E060A0E)
private val BADGE_BG_STRONG = Color(0xB3060A0E)
private val RING_TRACK = Color(0x38F2F6FA)
private val ON_PRIMARY = Color(0xFF06222B)
private val CHECK_RING_IDLE = Color(0xD9F2F6FA)
private val CHECK_BG = Color(0x59060A0E)
