// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.album
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xsh.lunaalbum.core.media.CameraFile
import com.xsh.lunaalbum.core.media.DownloadStatus
import com.xsh.lunaalbum.core.media.MediaKind
import com.xsh.lunaalbum.core.media.TransfersState
import com.xsh.lunaalbum.core.ui.TestTags
import com.xsh.lunaalbum.core.ui.theme.Primary

/** UI-SPEC tile：类型占位图 + 时长徽标 + 下载状态角标 + 选择勾 + 标题行。 */
@Composable
internal fun MediaTile(
    file: CameraFile,
    selected: Boolean,
    selectMode: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
            .clickable(enabled = selectMode, onClick = onClick)
            .testTag(TestTags.tile(file.id)),
    ) {
        Column {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(RATIO_SQUARE),
                contentAlignment = Alignment.Center,
            ) {
                KindIcon(kind = file.kind)
                if (file.duration.isNotEmpty()) {
                    DurationBadge(file.duration, TestTags.tileDuration(file.id), Modifier.align(Alignment.BottomEnd))
                }
                DownloadBadge(file.status, TestTags.tileDl(file.id), Modifier.align(Alignment.TopEnd))
                if (selectMode) {
                    SelectionCheck(selected, TestTags.tileCheck(file.id), Modifier.align(Alignment.TopStart))
                }
            }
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

/** 类型占位图（FR-006 缩略图实装后替换）：视频=播放三角，照片=山形。 */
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

/** UI-SPEC tile-badge：右下角时长文本（align 由 Box 调用点传入）。 */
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

/** UI-SPEC tile-dl：右上角下载状态角标（箭头/勾/圆弧进度，FR-014；align 由调用点传入）。 */
@Composable
private fun DownloadBadge(status: DownloadStatus, tag: String, modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier
            .padding(6.dp)
            .size(18.dp)
            .testTag(tag),
    ) {
        when (status) {
            DownloadStatus.Undownloaded -> {
                drawCircle(color = BADGE_BG, radius = size.minDimension / 2)
                val arrow = Path().apply {
                    moveTo(size.width * 0.5f, size.height * 0.28f)
                    lineTo(size.width * 0.5f, size.height * 0.65f)
                    moveTo(size.width * 0.34f, size.height * 0.51f)
                    lineTo(size.width * 0.5f, size.height * 0.68f)
                    lineTo(size.width * 0.66f, size.height * 0.51f)
                }
                drawPath(arrow, color = Color.White, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
            }
            DownloadStatus.Downloaded -> {
                drawCircle(color = Primary, radius = size.minDimension / 2)
                val check = Path().apply {
                    moveTo(size.width * 0.28f, size.height * 0.52f)
                    lineTo(size.width * 0.44f, size.height * 0.67f)
                    lineTo(size.width * 0.72f, size.height * 0.36f)
                }
                drawPath(check, color = ON_PRIMARY, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))
            }
            is DownloadStatus.Downloading -> {
                val pct = (status.pct.coerceIn(0, 100)) / HUNDRED_F
                drawArc(
                    color = BADGE_BG,
                    startAngle = ARC_START,
                    sweepAngle = FULL_SWEEP,
                    useCenter = false,
                    style = Stroke(width = 2.6.dp.toPx()),
                )
                drawArc(
                    color = Primary,
                    startAngle = ARC_START,
                    sweepAngle = FULL_SWEEP * pct,
                    useCenter = false,
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
    }
}

/** UI-SPEC tile-check：左上角选择勾（选择模式可见，选中实心；align 由调用点传入）。 */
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

/** UI-SPEC transfer-panel：传输摘要 + 每文件进度行。 */
@Composable
internal fun TransferPanel(state: TransfersState, modifier: Modifier = Modifier) {
    if (!state.active) return
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            .testTag(TestTags.TRANSFER_PANEL),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)) {
            Text(
                text = state.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag(TestTags.TP_HEAD),
            )
            state.items.forEach { item ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 4.dp)
                        .testTag(TestTags.tpRow(item.id)),
                ) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(WEIGHT_FILL)
                            .testTag(TestTags.tpName(item.id)),
                    )
                    Text(
                        text = item.statusLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = Primary,
                        modifier = Modifier.testTag(TestTags.tpStatus(item.id)),
                    )
                    Spacer(Modifier.size(8.dp))
                    ProgressBar(item.pct, TestTags.tpBar(item.id))
                }
            }
        }
    }
}

@Composable
private fun ProgressBar(pct: Int, tag: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(width = 72.dp, height = 3.dp)
            .background(MaterialTheme.colorScheme.outline, RoundedCornerShape(2.dp))
            .testTag(tag),
    ) {
        Box(
            Modifier
                .fillMaxWidth(pct.coerceIn(0, 100) / HUNDRED_F)
                .height(3.dp)
                .background(Primary, RoundedCornerShape(2.dp)),
        )
    }
}

private const val WEIGHT_FILL = 1f
private const val RATIO_SQUARE = 1f
private const val HUNDRED_F = 100f
private const val VIDEO_ICON_BG_ALPHA = 0.16f
private const val FULL_SWEEP = 360f
private const val ARC_START = -90f
private val ICON_STROKE_DP = 1.8.dp
private val BADGE_BG = Color(0xB3060A0E)
private val ON_PRIMARY = Color(0xFF06222B)
private val CHECK_RING_IDLE = Color(0xD9F2F6FA)
private val CHECK_BG = Color(0x59060A0E)
