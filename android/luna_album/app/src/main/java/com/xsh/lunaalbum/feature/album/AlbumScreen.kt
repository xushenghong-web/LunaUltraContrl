// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.album
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.xsh.lunaalbum.R
import com.xsh.lunaalbum.core.device.ControlState
import com.xsh.lunaalbum.core.ui.TestTags
import com.xsh.lunaalbum.core.ui.theme.Error
import com.xsh.lunaalbum.core.ui.theme.LunaAlbumTheme
import com.xsh.lunaalbum.core.ui.theme.Primary
import com.xsh.lunaalbum.core.ui.theme.RecPillText
import com.xsh.lunaalbum.feature.connect.ConnectScreen

/**
 * P1 相册 Tab（UI-SPEC page_P1 一比一）：未连接/连接中显示连接卡片；已连接/
 * 断连显示媒体库（状态条 + 列表区 + 底部工具行）。列表区 Stage 1 为加载
 * 提示，媒体网格随 Stage 2 目录层落地。
 */
@Composable
fun AlbumScreen(
    state: AlbumUiState,
    onConnect: () -> Unit,
    onReconnect: () -> Unit,
    onSelectToggle: () -> Unit,
    onStorageToggle: () -> Unit,
    onStrategyToggle: () -> Unit,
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
                modifier = modifier,
            )
    }
}

/** UI-SPEC lib-area：状态条 + 列表主体 + 底部工具行。 */
@Composable
private fun LibraryArea(
    state: AlbumUiState,
    onReconnect: () -> Unit,
    onSelectToggle: () -> Unit,
    onStorageToggle: () -> Unit,
    onStrategyToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        StatusRow(state, onReconnect)
        Box(
            modifier = Modifier
                .weight(WEIGHT_FILL)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            // Stage 1: catalog layer pending — the spec's loading hint holds
            // the body until the media grid lands (Stage 2).
            Text(
                text = stringResource(R.string.list_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 48.dp)
                    .testTag(TestTags.LIST_LOADING),
            )
        }
        ToolsRow(state, onSelectToggle, onStorageToggle, onStrategyToggle)
    }
}

/** UI-SPEC p2-top：连接点 + 状态文本（断连时追加"立即重连"）+ 文件数（Stage 2）。 */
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
    }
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

/** 已连接态预览（状态条 + 加载提示 + 工具行）。 */
@Preview(name = "P1 connected", widthDp = 360, heightDp = 696, showBackground = true)
@Composable
private fun AlbumConnectedPreview() {
    LunaAlbumTheme {
        AlbumScreen(
            state = AlbumUiState(view = AlbumView.Connected),
            onConnect = {}, onReconnect = {}, onSelectToggle = {}, onStorageToggle = {}, onStrategyToggle = {},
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
            onConnect = {}, onReconnect = {}, onSelectToggle = {}, onStorageToggle = {}, onStrategyToggle = {},
        )
    }
}

private const val WEIGHT_FILL = 1f
private const val CHIP_RADIUS_PERCENT = 50
private val CHIP_HEIGHT = 50.dp
private val WIDTH_HAIRLINE = 1.dp
