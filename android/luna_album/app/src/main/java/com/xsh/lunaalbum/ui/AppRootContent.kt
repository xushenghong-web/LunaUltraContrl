// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.ui
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.xsh.lunaalbum.R
import com.xsh.lunaalbum.core.device.CameraNotice
import com.xsh.lunaalbum.core.di.AppContainer
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.media.CameraFile
import com.xsh.lunaalbum.core.media.MediaNotice
import com.xsh.lunaalbum.core.ui.TestTags
import com.xsh.lunaalbum.feature.album.AlbumScreen
import com.xsh.lunaalbum.feature.album.AlbumUiState
import com.xsh.lunaalbum.feature.album.AlbumViewModel
import com.xsh.lunaalbum.feature.preview.PreviewCallbacks
import com.xsh.lunaalbum.feature.preview.PreviewScreen
import com.xsh.lunaalbum.feature.settings.SettingsScreen
import com.xsh.lunaalbum.feature.settings.SettingsUiState
import com.xsh.lunaalbum.feature.settings.SettingsViewModel
import kotlin.math.cos
import kotlin.math.sin

/**
 * Root host: bottom dual-tab navigation (album / settings, FR-017) plus the
 * snackbar that renders one-shot [CameraNotice]s (UI-SPEC `toast` actions).
 * Breadcrumbs mirror the prototype engine format (`<el> <on>` / `page <P>`).
 */
@Composable
fun AppRootContent(
    container: AppContainer,
    ensurePermissions: (onGranted: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    albumViewModel: AlbumViewModel = viewModel(
        factory = remember {
            viewModelFactory {
                initializer {
                    AlbumViewModel(container.gateway, container.mediaMediator, container.settingsStore)
                }
            }
        },
    ),
    settingsViewModel: SettingsViewModel = viewModel(
        factory = remember {
            viewModelFactory { initializer { SettingsViewModel(container.settingsStore) } }
        },
    ),
) {
    val albumState by albumViewModel.uiState.collectAsStateWithLifecycle()
    val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var selectedTab by rememberSaveable { mutableIntStateOf(TAB_ALBUM) }
    var showVpnDialog by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val inPreview = selectedTab == TAB_ALBUM &&
        albumState.previewIndex != null &&
        albumState.catalog.files.isNotEmpty()

    LaunchedEffect(selectedTab, inPreview) {
        L.breadcrumb("page ${if (inPreview) "P3" else if (selectedTab == TAB_ALBUM) "P1" else "P2"}")
    }
    SnackbarNotices(container = container, snackbar = snackbar)

    Box(modifier.fillMaxSize()) {
        if (inPreview) {
            PreviewScreen(
                files = albumState.catalog.files,
                initialIndex = albumState.previewIndex ?: 0,
                isMock = container.mockMode,
                callbacks = previewCallbacksOf(albumViewModel),
            )
        } else {
            DualTabLayout(selectedTab = selectedTab, onSelectTab = { selectedTab = it }) {
                TabHost(
                    selectedTab = selectedTab,
                    albumState = albumState,
                    settingsState = settingsState,
                    onConnect = {
                        guardAgainstVpn(context, container.mockMode, { showVpnDialog = true }) {
                            ensurePermissions { albumViewModel.onConnect() }
                        }
                    },
                    onSelectToggle = albumViewModel::onSelectToggle,
                    onStorageToggle = albumViewModel::onStorageToggle,
                    onStrategyToggle = albumViewModel::onStrategyToggle,
                    onSelectAll = albumViewModel::onSelectAll,
                    onTileTap = albumViewModel::onTileTap,
                    onDragSelectStart = albumViewModel::onDragSelectStart,
                    onDragSelectMove = albumViewModel::onDragSelectMove,
                    onDragSelectEnd = albumViewModel::onDragSelectEnd,
                    onDownload = albumViewModel::onDownload,
                    onDeleteConfirm = albumViewModel::onDeleteConfirm,
                    peekThumb = albumViewModel::peekThumbnail,
                    loadThumb = albumViewModel::loadThumbnail,
                    onPickPath = settingsViewModel::onPickPath,
                    onPickStrategy = settingsViewModel::onPickStrategy,
                )
            }
        }
        SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
        VpnWarningHost(visible = showVpnDialog, onDismiss = { showVpnDialog = false })
    }
}

private fun previewCallbacksOf(albumViewModel: AlbumViewModel): PreviewCallbacks = PreviewCallbacks(
    peekThumb = albumViewModel::peekThumbnail,
    loadThumb = albumViewModel::loadThumbnail,
    resolveLocalUri = albumViewModel::resolveLocalMediaUri,
    onBack = {
        L.breadcrumb("btn_preview_back click")
        albumViewModel.onPreviewClose()
    },
    onDownload = { file ->
        L.breadcrumb("btn_preview_download click")
        albumViewModel.onDownloadSingle(file)
    },
    onDelete = { file ->
        L.breadcrumb("btn_preview_delete click")
        albumViewModel.onDeleteSingle(file)
    },
)

@Composable
private fun DualTabLayout(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Box(Modifier.weight(WEIGHT_FILL)) { content() }
        TabBar(selected = selectedTab, onSelect = onSelectTab)
    }
}

/** Gateway/media one-shot notices → snackbar (UI-SPEC toast actions). */
@Composable
private fun SnackbarNotices(container: AppContainer, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        container.gateway.notices.collect { notice ->
            if (notice is CameraNotice.Reconnected) {
                snackbar.showSnackbar(context.getString(R.string.toast_reconnected))
            }
        }
    }
    LaunchedEffect(Unit) {
        container.mediaMediator.notices.collect { notice ->
            when (notice) {
                MediaNotice.SavedToGallery ->
                    snackbar.showSnackbar(context.getString(R.string.toast_saved_to_gallery))
                MediaNotice.Deleted ->
                    snackbar.showSnackbar(context.getString(R.string.toast_deleted))
                is MediaNotice.DownloadFailed ->
                    snackbar.showSnackbar(context.getString(R.string.toast_download_failed, notice.detail))
            }
        }
    }
}

/** Tab content switch with per-element breadcrumbs (engine `<el> <on>` format). */

@Composable
private fun TabHost(
    selectedTab: Int,
    albumState: AlbumUiState,
    settingsState: SettingsUiState,
    onConnect: () -> Unit,
    onSelectToggle: () -> Unit,
    onStorageToggle: () -> Unit,
    onStrategyToggle: () -> Unit,
    onSelectAll: () -> Unit,
    onTileTap: (String) -> Unit,
    onDragSelectStart: (Int) -> Unit,
    onDragSelectMove: (Int) -> Unit,
    onDragSelectEnd: () -> Unit,
    onDownload: () -> Unit,
    onDeleteConfirm: () -> Unit,
    peekThumb: (String) -> Bitmap?,
    loadThumb: suspend (CameraFile) -> Bitmap?,
    onPickPath: (String) -> Unit,
    onPickStrategy: (String) -> Unit,
) {
    when (selectedTab) {
        TAB_ALBUM -> AlbumScreen(
            state = albumState,
            onConnect = { L.breadcrumb("btn_connect click"); onConnect() },
            onSelectToggle = { L.breadcrumb("btn_select click"); onSelectToggle() },
            onStorageToggle = { L.breadcrumb("btn_storage click"); onStorageToggle() },
            onStrategyToggle = { L.breadcrumb("btn_strategy click"); onStrategyToggle() },
            onSelectAll = { L.breadcrumb("btn_select_all click"); onSelectAll() },
            onTileTap = { id: String -> L.breadcrumb("tile_$id click"); onTileTap(id) },
            onDragSelectStart = onDragSelectStart,
            onDragSelectMove = onDragSelectMove,
            onDragSelectEnd = onDragSelectEnd,
            onDownload = { L.breadcrumb("btn_download click"); onDownload() },
            onDeleteConfirm = { L.breadcrumb("dlg_delete_ok click"); onDeleteConfirm() },
            peekThumb = peekThumb,
            loadThumb = loadThumb,
        )
        else -> SettingsScreen(
            state = settingsState,
            onPickPath = { path: String -> L.breadcrumb("path_$path click"); onPickPath(path) },
            onPickStrategy = { strategy: String ->
                L.breadcrumb("opt_$strategy click"); onPickStrategy(strategy)
            },
        )
    }
}

/** UI-SPEC #tabbar：56dp 双 Tab，选中主色；相册/设置图标为 Canvas 绘制。 */
@Composable
private fun TabBar(selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .border(WIDTH_HAIRLINE, MaterialTheme.colorScheme.outline, RectangleShape)
            .navigationBarsPadding(),
    ) {
        TabButton(
            label = stringResource(R.string.tab_album),
            selected = selected == TAB_ALBUM,
            icon = { tint: Color -> AlbumTabIcon(tint) },
            onClick = { onSelect(TAB_ALBUM) },
            tag = TestTags.BTN_TAB_ALBUM,
            modifier = Modifier.weight(WEIGHT_FILL),
        )
        TabButton(
            label = stringResource(R.string.tab_settings),
            selected = selected == TAB_SETTINGS,
            icon = { tint: Color -> SettingsTabIcon(tint) },
            onClick = { onSelect(TAB_SETTINGS) },
            tag = TestTags.BTN_TAB_SETTINGS,
            modifier = Modifier.weight(WEIGHT_FILL),
        )
    }
}

@Composable
private fun TabButton(
    label: String,
    selected: Boolean,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .height(TAB_HEIGHT)
            .clickable(onClick = onClick)
            .padding(top = 7.dp, bottom = 5.dp)
            .testTag(tag)
            .semantics { contentDescription = label },
    ) {
        Box(Modifier.size(ICON_SIZE)) { icon(tint) }
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = tint,
        )
    }
}

/** 相册 Tab 图标：照片框 + 山形（UI-SPEC tabbar SVG 一比一）。 */
@Composable
private fun AlbumTabIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(ICON_SIZE)) {
        val stroke = Stroke(width = STROKE_DP.toPx())
        drawRoundRect(
            color = tint,
            topLeft = Offset(x = size.width * 0.125f, y = size.width * 0.208f),
            size = Size(size.width * 0.75f, size.height * 0.625f),
            cornerRadius = CornerRadius(size.width * 0.1f),
            style = stroke,
        )
        drawCircle(
            color = tint,
            radius = size.width * 0.07f,
            center = Offset(x = size.width * 0.354f, y = size.height * 0.417f),
        )
        val mountain = Path().apply {
            moveTo(size.width * 0.208f, size.height * 0.688f)
            lineTo(size.width * 0.396f, size.height * 0.479f)
            lineTo(size.width * 0.542f, size.height * 0.625f)
            lineTo(size.width * 0.646f, size.height * 0.521f)
            lineTo(size.width * 0.792f, size.height * 0.688f)
        }
        drawPath(mountain, color = tint, style = stroke)
    }
}

/** 设置 Tab 图标：中心圆 + 八向刻度（UI-SPEC tabbar SVG 一比一）。 */
@Composable
private fun SettingsTabIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(ICON_SIZE)) {
        val stroke = Stroke(width = STROKE_DP.toPx(), cap = StrokeCap.Round)
        drawCircle(
            color = tint,
            radius = size.width * 0.133f,
            center = Offset(x = size.width * 0.5f, y = size.height * 0.5f),
            style = stroke,
        )
        val inner = size.width * 0.117f
        val outer = size.width * 0.383f
        repeat(TIMES_EIGHT) { i ->
            val angle = Math.toRadians((i * ROTATION_STEP).toDouble())
            val cosX = cos(angle).toFloat()
            val sinY = sin(angle).toFloat()
            drawLine(
                color = tint,
                start = Offset(x = size.width * 0.5f + inner * cosX, y = size.height * 0.5f + inner * sinY),
                end = Offset(x = size.width * 0.5f + outer * cosX, y = size.height * 0.5f + outer * sinY),
                strokeWidth = STROKE_DP.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

private const val TAB_ALBUM = 0
private const val TAB_SETTINGS = 1
private const val WEIGHT_FILL = 1f
private const val TIMES_EIGHT = 8
private const val ROTATION_STEP = 45
private val STROKE_DP = 2.dp
private val TAB_HEIGHT = 56.dp
private val ICON_SIZE = 22.dp
private val WIDTH_HAIRLINE = 1.dp
