// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.preview

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.xsh.lunaalbum.R
import com.xsh.lunaalbum.core.media.CameraFile
import com.xsh.lunaalbum.core.media.DownloadStatus
import com.xsh.lunaalbum.core.media.MediaKind
import com.xsh.lunaalbum.core.ui.TestTags
import com.xsh.lunaalbum.core.ui.theme.LunaAlbumTheme
import com.xsh.lunaalbum.core.ui.theme.OnSuccess
import com.xsh.lunaalbum.core.ui.theme.Primary
import com.xsh.lunaalbum.core.ui.theme.Success
import kotlinx.coroutines.launch

/**
 * P3 full-screen media preview page (R1.4 FR-011):
 * - HorizontalPager swipe + prev/next buttons
 * - Inline Media3 ExoPlayer for videos (local → 720p `.lrv` proxy → raw `.mp4`)
 * - Pinch-zoomable original photo viewer for stills
 * - Quick download (green progress/done feedback) & delete with confirmation
 */
@Composable
fun PreviewScreen(
    files: List<CameraFile>,
    initialIndex: Int,
    isMock: Boolean,
    callbacks: PreviewCallbacks,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = callbacks.onBack)
    if (files.isEmpty()) {
        LaunchedEffect(Unit) { callbacks.onBack() }
        return
    }
    val safeStart = initialIndex.coerceIn(0, files.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeStart, pageCount = { files.size })
    val currentFile = files[pagerState.currentPage.coerceIn(0, files.lastIndex)]
    var deleteDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PREVIEW_BG)
            .statusBarsPadding()
            .testTag(TestTags.PAGE_P3),
    ) {
        PreviewTopBar(
            file = currentFile,
            pageIndex = pagerState.currentPage,
            total = files.size,
            onBack = callbacks.onBack,
        )
        PreviewPagerStage(
            files = files,
            pagerState = pagerState,
            isMock = isMock,
            callbacks = callbacks,
            modifier = Modifier
                .weight(WEIGHT_FILL)
                .fillMaxWidth(),
        )
        PreviewBottomActions(
            file = currentFile,
            onDelete = { deleteDialog = true },
            onDownload = { callbacks.onDownload(currentFile) },
        )
    }

    if (deleteDialog) {
        PreviewDeleteDialog(
            onDismiss = { deleteDialog = false },
            onConfirm = {
                deleteDialog = false
                callbacks.onDelete(currentFile)
            },
        )
    }
}

@Composable
private fun PreviewPagerStage(
    files: List<CameraFile>,
    pagerState: androidx.compose.foundation.pager.PagerState,
    isMock: Boolean,
    callbacks: PreviewCallbacks,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    Box(modifier = modifier.testTag(TestTags.PREVIEW_STAGE)) {
        HorizontalPager(
            state = pagerState,
            key = { idx -> files[idx].id },
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            PreviewMediaPage(
                file = files[page],
                isActivePage = pagerState.currentPage == page,
                isMock = isMock,
                callbacks = callbacks,
            )
        }
        if (pagerState.currentPage > 0) {
            NavArrowButton(
                symbol = "‹",
                tag = TestTags.BTN_PREVIEW_PREV,
                onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) } },
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 10.dp),
            )
        }
        if (pagerState.currentPage < files.lastIndex) {
            NavArrowButton(
                symbol = "›",
                tag = TestTags.BTN_PREVIEW_NEXT,
                onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) } },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 10.dp),
            )
        }
    }
}

@Composable
private fun PreviewDeleteDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dlg_delete_title)) },
        text = { Text(stringResource(R.string.dlg_delete_text)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.dlg_delete_ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dlg_delete_cancel)) }
        },
    )
}

@Composable
private fun PreviewMediaPage(
    file: CameraFile,
    isActivePage: Boolean,
    isMock: Boolean,
    callbacks: PreviewCallbacks,
) {
    var localUri by remember(file.id, file.status) { mutableStateOf<Uri?>(null) }
    var thumb by remember(file.id) { mutableStateOf(callbacks.peekThumb(file.id)) }
    var videoStream by remember(file.id) { mutableStateOf(VideoStreamKind.PROXY_720P) }

    LaunchedEffect(file.id, file.status, isMock) {
        if (thumb == null) thumb = callbacks.loadThumb(file)
        localUri = if (!isMock && file.status == DownloadStatus.Downloaded) {
            callbacks.resolveLocalUri(file)
        } else {
            null
        }
    }

    val streamTagText = when (file.kind) {
        MediaKind.VIDEO -> when (videoStream) {
            VideoStreamKind.LOCAL -> stringResource(R.string.preview_stream_local_video)
            VideoStreamKind.PROXY_720P -> stringResource(R.string.preview_stream_proxy)
            VideoStreamKind.CAMERA_RAW -> stringResource(R.string.preview_stream_raw)
        }
        MediaKind.PHOTO, MediaKind.FILE -> if (localUri != null || file.status == DownloadStatus.Downloaded) {
            stringResource(R.string.preview_stream_local_photo)
        } else {
            stringResource(R.string.preview_stream_camera_photo)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag(TestTags.PREVIEW_MEDIA),
    ) {
        when (file.kind) {
            MediaKind.VIDEO -> InlineVideoPlayer(
                file = file,
                localUri = localUri,
                isActivePage = isActivePage,
                isMock = isMock,
                poster = thumb,
                onStreamKindChange = { videoStream = it },
                modifier = Modifier.fillMaxSize(),
            )
            MediaKind.PHOTO, MediaKind.FILE -> ZoomablePhotoView(
                file = file,
                localUri = localUri,
                isMock = isMock,
                placeholder = thumb,
                modifier = Modifier.fillMaxSize(),
            )
        }
        StreamPill(
            text = streamTagText,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 12.dp, top = 12.dp),
        )
    }
}

@Composable
private fun PreviewTopBar(
    file: CameraFile,
    pageIndex: Int,
    total: Int,
    onBack: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(TOP_BAR_HEIGHT)
            .background(TOP_BAR_BG)
            .border(WIDTH_HAIRLINE, MaterialTheme.colorScheme.outline, RectangleShape)
            .padding(horizontal = 12.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                .border(WIDTH_HAIRLINE, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                .clickable(onClick = onBack)
                .testTag(TestTags.BTN_PREVIEW_BACK),
        ) {
            Text(
                text = "←",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Column(Modifier.weight(WEIGHT_FILL)) {
            Text(
                text = file.id,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag(TestTags.PREVIEW_TITLE),
            )
            Text(
                text = file.caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag(TestTags.PREVIEW_SUB),
            )
        }
        Text(
            text = stringResource(R.string.preview_index_format, pageIndex + 1, total),
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(TestTags.PREVIEW_INDEX),
        )
    }
}

@Composable
private fun StreamPill(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(PILL_BG, RoundedCornerShape(999.dp))
            .border(WIDTH_HAIRLINE, PILL_BORDER, RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .testTag(TestTags.PREVIEW_STREAM_TAG),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = Primary,
        )
    }
}

@Composable
private fun NavArrowButton(
    symbol: String,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(34.dp)
            .background(NAV_BG, CircleShape)
            .border(WIDTH_HAIRLINE, PILL_BORDER, CircleShape)
            .clickable(onClick = onClick)
            .testTag(tag),
    ) {
        Text(
            text = symbol,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun PreviewBottomActions(
    file: CameraFile,
    onDelete: () -> Unit,
    onDownload: () -> Unit,
) {
    val isDone = file.status == DownloadStatus.Downloaded
    val dlLabel = when (val st = file.status) {
        DownloadStatus.Downloaded -> stringResource(R.string.preview_downloaded)
        is DownloadStatus.Downloading -> "${st.pct}%"
        DownloadStatus.Undownloaded -> stringResource(R.string.btn_download)
    }
    val dlContainer = if (isDone || file.status is DownloadStatus.Downloading) {
        Success
    } else {
        MaterialTheme.colorScheme.primary
    }
    val dlContent = if (isDone || file.status is DownloadStatus.Downloading) {
        OnSuccess
    } else {
        MaterialTheme.colorScheme.onPrimary
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .border(WIDTH_HAIRLINE, MaterialTheme.colorScheme.outline, RectangleShape)
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp)
            .testTag(TestTags.PREVIEW_ACTIONS),
    ) {
        OutlinedButton(
            onClick = onDelete,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
            modifier = Modifier
                .weight(WEIGHT_FILL)
                .height(ACTION_BTN_HEIGHT)
                .testTag(TestTags.BTN_PREVIEW_DELETE),
        ) {
            Text(text = stringResource(R.string.btn_delete), style = MaterialTheme.typography.titleMedium)
        }
        Button(
            onClick = { if (!isDone) onDownload() },
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = dlContainer,
                contentColor = dlContent,
            ),
            modifier = Modifier
                .weight(WEIGHT_FILL)
                .height(ACTION_BTN_HEIGHT)
                .testTag(TestTags.BTN_PREVIEW_DOWNLOAD),
        ) {
            Text(text = dlLabel, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Preview(name = "P3 video preview", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun PreviewScreenVideoPreview() {
    LunaAlbumTheme {
        PreviewScreen(
            files = com.xsh.lunaalbum.core.media.specFiles(),
            initialIndex = 0,
            isMock = true,
            callbacks = PreviewCallbacks(
                peekThumb = { null },
                loadThumb = { null },
                resolveLocalUri = { null },
                onBack = {},
                onDownload = {},
                onDelete = {},
            ),
        )
    }
}

private const val WEIGHT_FILL = 1f
private val TOP_BAR_HEIGHT = 56.dp
private val ACTION_BTN_HEIGHT = 46.dp
private val WIDTH_HAIRLINE = 1.dp
private val PREVIEW_BG = Color(0xFF06090D)
private val TOP_BAR_BG = Color(0xEB0E141B)
private val PILL_BG = Color(0xB8060A0E)
private val PILL_BORDER = Color(0x29F2F6FA)
private val NAV_BG = Color(0x8C060A0E)
