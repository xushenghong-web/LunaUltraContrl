// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.album
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.xsh.lunaalbum.R
import com.xsh.lunaalbum.core.device.ControlState
import com.xsh.lunaalbum.core.media.ListState
import com.xsh.lunaalbum.core.ui.TestTags
import com.xsh.lunaalbum.core.ui.theme.Error
import com.xsh.lunaalbum.core.ui.theme.LunaAlbumTheme
import com.xsh.lunaalbum.core.ui.theme.Primary
import com.xsh.lunaalbum.core.ui.theme.RecPillText
import com.xsh.lunaalbum.feature.connect.ConnectScreen

/**
 * P1 相册 Tab（UI-SPEC page_P1 一比一）：未连接/连接中显示连接卡片；已连接/
 * 断连显示媒体库（状态条 + 网格/加载/空态 + 传输面板 + 选择操作条 + 工具行）。
 */
@Composable
fun AlbumScreen(
    state: AlbumUiState,
    onConnect: () -> Unit,
    onReconnect: () -> Unit,
    onSelectToggle: () -> Unit,
    onStorageToggle: () -> Unit,
    onStrategyToggle: () -> Unit,
    onSelectAll: () -> Unit,
    onTileTap: (String) -> Unit,
    onTileLongPress: (String) -> Unit,
    onDragOver: (Collection<String>, Boolean) -> Unit,
    onDownload: () -> Unit,
    onDeleteConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (state.view) {
        AlbumView.Disconnected, AlbumView.Connecting ->
            ConnectScreen(state = state.connect, onConnect = onConnect, modifier = modifier)
        AlbumView.Connected, AlbumView.Offline ->
            LibraryArea(
                state = state,
                onReconnect = onReconnect,
                onSelectToggle = onSelectToggle,
                onStorageToggle = onStorageToggle,
                onStrategyToggle = onStrategyToggle,
                onSelectAll = onSelectAll,
                onTileTap = onTileTap,
                onTileLongPress = onTileLongPress,
                onDragOver = onDragOver,
                onDownload = onDownload,
                onDeleteConfirm = onDeleteConfirm,
                modifier = modifier,
            )
    }
}

/** UI-SPEC lib-area：状态条 + 列表主体 + 传输面板 + 选择条 + 底部工具行。 */
@Composable
private fun LibraryArea(
    state: AlbumUiState,
    onReconnect: () -> Unit,
    onSelectToggle: () -> Unit,
    onStorageToggle: () -> Unit,
    onStrategyToggle: () -> Unit,
    onSelectAll: () -> Unit,
    onTileTap: (String) -> Unit,
    onTileLongPress: (String) -> Unit,
    onDragOver: (Collection<String>, Boolean) -> Unit,
    onDownload: () -> Unit,
    onDeleteConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var deleteDialog by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        StatusRow(state, onReconnect)
        Box(Modifier.weight(WEIGHT_FILL)) {
            when (state.catalog.state) {
                ListState.LOADING -> ListHint(stringResource(R.string.list_loading), TestTags.LIST_LOADING)
                ListState.EMPTY -> ListHint(stringResource(R.string.list_empty), TestTags.LIST_EMPTY)
                ListState.OK -> MediaGrid(state, onTileTap, onTileLongPress, onDragOver)
            }
        }
        TransferPanel(state.transfers)
        if (state.selectMode) {
            SelectionBar(state, onSelectAll, onDownload, onDelete = { deleteDialog = true })
        }
        ToolsRow(state, onSelectToggle, onStorageToggle, onStrategyToggle)
    }
    if (deleteDialog) {
        DeleteDialog(
            onDismiss = { deleteDialog = false },
            onConfirm = {
                deleteDialog = false
                onDeleteConfirm()
            },
        )
    }
}

/** UI-SPEC p2-top：连接点 + 状态文本（断连时追加“立即重连”）+ 文件数。 */
@Composable
private fun StatusRow(state: AlbumUiState, onReconnect: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
    ) {
        Box(
            Modifier
                .size(8.dp)
                .background(if (state.view == AlbumView.Offline) Error else Primary, CircleShape)
                .testTag(if (state.view == AlbumView.Offline) TestTags.LINK_DOT_BAD else TestTags.LINK_DOT),
        )
        Spacer(Modifier.size(8.dp))
        Text(
            text = stringResource(
                if (state.view == AlbumView.Offline) R.string.link_offline else R.string.link_connected,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(TestTags.LINK_TEXT),
        )
        if (state.view == AlbumView.Offline) {
            Spacer(Modifier.size(8.dp))
            ToolChip(
                text = stringResource(R.string.btn_reconnect),
                warn = true,
                tag = TestTags.BTN_RECONNECT,
                onClick = onReconnect,
            )
        }
        Spacer(Modifier.weight(WEIGHT_FILL))
        if (state.catalog.state == ListState.OK) {
            Text(
                text = stringResource(R.string.file_count_format, state.fileCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(TestTags.FILE_COUNT),
            )
        }
    }
}

@Composable
private fun ListHint(text: String, tag: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp)
            .testTag(tag),
    )
}

/**
 * 磁贴网格 + 长按起拖的连续选择（FR-015）。长按手势只由网格级
 * detectDragGesturesAfterLongPress 承接（避免与磁贴 clickable 竞争）：
 * 起拖 = 进入选择并选中该磁贴；起拖磁贴已选 → 拖动为去选，否则为加选。
 */
@Composable
private fun MediaGrid(
    state: AlbumUiState,
    onTileTap: (String) -> Unit,
    onTileLongPress: (String) -> Unit,
    onDragOver: (Collection<String>, Boolean) -> Unit,
) {
    val gridState: LazyGridState = rememberLazyGridState()
    LazyVerticalGrid(
        columns = GridCells.Fixed(GRID_COLUMNS),
        state = gridState,
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag(TestTags.MEDIA_GRID)
            .pointerInput(state.selectMode) {
                var removeMode = false
                detectDragGesturesAfterLongPress(
                    onDragStart = { position ->
                        val fileId = fileIdAt(gridState, position)
                        if (fileId != null) {
                            removeMode = fileId in state.selected
                            onTileLongPress(fileId)
                            onDragOver(listOf(fileId), removeMode)
                        }
                    },
                    onDrag = { change, _ ->
                        val hit = fileIdsAt(gridState, change.position)
                        if (hit.isNotEmpty()) onDragOver(hit, removeMode)
                    },
                )
            },
    ) {
        items(state.catalog.files, key = { it.id }) { file ->
            MediaTile(
                file = file,
                selected = file.id in state.selected,
                selectMode = state.selectMode,
                onClick = { onTileTap(file.id) },
            )
        }
    }
}

/** 拖动命中的磁贴 id（可见项矩形含触点）。 */
private fun fileIdsAt(gridState: LazyGridState, position: Offset): List<String> =
    gridState.layoutInfo.visibleItemsInfo
        .filter { info ->
            val x = info.offset.x
            val y = info.offset.y
            val inX = position.x >= x && position.x < x + info.size.width
            val inY = position.y >= y && position.y < y + info.size.height
            inX && inY
        }
        .mapNotNull { info -> info.key as? String }

private fun fileIdAt(gridState: LazyGridState, position: Offset): String? =
    fileIdsAt(gridState, position).firstOrNull()

/** UI-SPEC sel-bar：已选 N 项 + 全选/选同天 + 删除 + 下载。 */
@Composable
private fun SelectionBar(
    state: AlbumUiState,
    onSelectAll: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(TestTags.SEL_BAR),
    ) {
        Text(
            text = stringResource(R.string.sel_text_format, state.selected.size),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .weight(WEIGHT_FILL)
                .testTag(TestTags.SEL_TEXT),
        )
        OutlinedButton(
            onClick = onSelectAll,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
            modifier = Modifier.testTag(TestTags.BTN_SELECT_ALL),
        ) {
            Text(
                text = stringResource(
                    if (state.selectAllLabelOn) R.string.btn_select_same_day else R.string.btn_select_all,
                ),
            )
        }
        Spacer(Modifier.size(8.dp))
        OutlinedButton(
            onClick = onDelete,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
            modifier = Modifier.testTag(TestTags.BTN_DELETE),
        ) {
            Text(text = stringResource(R.string.btn_delete))
        }
        Spacer(Modifier.size(8.dp))
        androidx.compose.material3.Button(
            onClick = onDownload,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            modifier = Modifier.testTag(TestTags.BTN_DOWNLOAD),
        ) {
            Text(text = stringResource(R.string.btn_download))
        }
    }
}

/** UI-SPEC dialogs.dlg_delete：删除二次确认。 */
@Composable
private fun DeleteDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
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

/** UI-SPEC p2-tools：三个等宽等距 chip（高 50dp、titleMedium，与开始连接按钮一致）。 */
@Composable
private fun ToolsRow(
    state: AlbumUiState,
    onSelectToggle: () -> Unit,
    onStorageToggle: () -> Unit,
    onStrategyToggle: () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .border(WIDTH_HAIRLINE, MaterialTheme.colorScheme.outline, RectangleShape)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
    ) {
        ToolChip(
            text = stringResource(
                if (state.selectLabelOn) R.string.btn_select_cancel else R.string.btn_select,
            ),
            tag = TestTags.BTN_SELECT,
            onClick = onSelectToggle,
            modifier = Modifier.weight(WEIGHT_FILL),
        )
        ToolChip(
            text = stringResource(
                if (state.storageLabelOn) R.string.btn_storage_sd else R.string.btn_storage_internal,
            ),
            tag = TestTags.BTN_STORAGE,
            onClick = onStorageToggle,
            modifier = Modifier.weight(WEIGHT_FILL),
        )
        ToolChip(
            text = stringResource(
                if (state.strategyLabelOn) R.string.btn_strategy_raw else R.string.btn_strategy_proxy,
            ),
            tag = TestTags.BTN_STRATEGY,
            onClick = onStrategyToggle,
            modifier = Modifier.weight(WEIGHT_FILL),
        )
    }
}

@Composable
private fun ToolChip(
    text: String,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    warn: Boolean = false,
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(CHIP_RADIUS_PERCENT),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = if (warn) RecPillText else MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(0.dp),
        modifier = modifier
            .height(CHIP_HEIGHT)
            .testTag(tag),
    ) {
        Text(text = text, style = MaterialTheme.typography.titleMedium)
    }
}

/** 已连接态预览（状态条 + 网格 + 工具行；8 个 spec 文件，f2 已下载）。 */
@Preview(name = "P1 connected", widthDp = 360, heightDp = 696, showBackground = true)
@Composable
private fun AlbumConnectedPreview() {
    LunaAlbumTheme {
        AlbumScreen(
            state = AlbumUiState(view = AlbumView.Connected, catalog = previewCatalog()),
            onConnect = {}, onReconnect = {}, onSelectToggle = {}, onStorageToggle = {},
            onStrategyToggle = {}, onSelectAll = {}, onTileTap = {}, onTileLongPress = {},
            onDragOver = { _, _ -> }, onDownload = {}, onDeleteConfirm = {},
        )
    }
}

/** 断连态预览（红色点 + 立即重连）。 */
@Preview(name = "P1 offline", widthDp = 360, heightDp = 696, showBackground = true)
@Composable
private fun AlbumOfflinePreview() {
    LunaAlbumTheme {
        AlbumScreen(
            state = AlbumUiState(view = AlbumView.Offline, control = ControlState(offline = true)),
            onConnect = {}, onReconnect = {}, onSelectToggle = {}, onStorageToggle = {},
            onStrategyToggle = {}, onSelectAll = {}, onTileTap = {}, onTileLongPress = {},
            onDragOver = { _, _ -> }, onDownload = {}, onDeleteConfirm = {},
        )
    }
}

private fun previewCatalog(): com.xsh.lunaalbum.core.media.MediaCatalogState =
    com.xsh.lunaalbum.core.media.MediaCatalogState(
        state = ListState.OK,
        files = com.xsh.lunaalbum.core.media.specFiles(),
    )

private const val WEIGHT_FILL = 1f
private const val GRID_COLUMNS = 3
private const val CHIP_RADIUS_PERCENT = 50
private val CHIP_HEIGHT = 50.dp
private val WIDTH_HAIRLINE = 1.dp
