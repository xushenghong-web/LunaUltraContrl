// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.xsh.lunaalbum.R
import com.xsh.lunaalbum.core.di.SettingsStore
import com.xsh.lunaalbum.core.ui.TestTags
import com.xsh.lunaalbum.core.ui.theme.DotPending
import com.xsh.lunaalbum.core.ui.theme.LunaAlbumTheme
import com.xsh.lunaalbum.core.ui.theme.Primary

/**
 * P2 设置 Tab（UI-SPEC page_P2 一比一）：下载路径三预设单选 + 视频下载默认
 * 策略 + 关于。选项值持久化在 [SettingsStore]（FR-009/FR-017）。
 */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onPickPath: (String) -> Unit,
    onPickStrategy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Text(
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag(TestTags.SETTINGS_TITLE),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            PathCard(state.downloadPath, onPickPath)
            Spacer(Modifier.size(8.dp))
            StrategyCard(state.strategy, onPickStrategy)
            Spacer(Modifier.size(8.dp))
            AboutCard()
        }
    }
}

@Composable
private fun PathCard(selected: String, onPick: (String) -> Unit) {
    SettingCard(cardTag = TestTags.CARD_PATH, labelTag = TestTags.LABEL_PATH, label = R.string.label_path) {
        OptionRow(
            tag = TestTags.PATH_DCIM,
            name = stringResource(R.string.path_dcim_name),
            sub = stringResource(R.string.path_dcim_sub),
            selected = selected == SettingsStore.PATH_DCIM,
            onClick = { onPick(SettingsStore.PATH_DCIM) },
        )
        OptionRow(
            tag = TestTags.PATH_MOVIES,
            name = stringResource(R.string.path_movies_name),
            sub = stringResource(R.string.path_movies_sub),
            selected = selected == SettingsStore.PATH_MOVIES,
            onClick = { onPick(SettingsStore.PATH_MOVIES) },
        )
        OptionRow(
            tag = TestTags.PATH_DOWNLOAD,
            name = stringResource(R.string.path_download_name),
            sub = stringResource(R.string.path_download_sub),
            selected = selected == SettingsStore.PATH_DOWNLOAD,
            onClick = { onPick(SettingsStore.PATH_DOWNLOAD) },
        )
    }
}

@Composable
private fun StrategyCard(selected: String, onPick: (String) -> Unit) {
    SettingCard(
        cardTag = TestTags.CARD_STRATEGY,
        labelTag = TestTags.LABEL_STRATEGY,
        label = R.string.label_strategy,
    ) {
        OptionRow(
            tag = TestTags.OPT_RAW,
            name = stringResource(R.string.opt_raw_name),
            sub = stringResource(R.string.opt_raw_sub),
            selected = selected == SettingsStore.STRATEGY_RAW,
            onClick = { onPick(SettingsStore.STRATEGY_RAW) },
        )
        OptionRow(
            tag = TestTags.OPT_PROXY,
            name = stringResource(R.string.opt_proxy_name),
            sub = stringResource(R.string.opt_proxy_sub),
            selected = selected == SettingsStore.STRATEGY_PROXY,
            onClick = { onPick(SettingsStore.STRATEGY_PROXY) },
        )
    }
}

@Composable
private fun AboutCard() {
    SettingCard(cardTag = TestTags.CARD_ABOUT, labelTag = TestTags.LABEL_ABOUT, label = R.string.label_about) {
        Text(
            text = stringResource(R.string.about_version),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(vertical = 3.dp)
                .testTag(TestTags.ABOUT_VERSION),
        )
        Text(
            text = stringResource(R.string.about_conn),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(vertical = 3.dp)
                .testTag(TestTags.ABOUT_CONN),
        )
    }
}

@Composable
private fun SettingCard(
    cardTag: String,
    labelTag: String,
    label: Int,
    content: @Composable () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(cardTag),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = stringResource(label),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(bottom = 8.dp)
                    .testTag(labelTag),
            )
            content()
        }
    }
}

@Composable
private fun OptionRow(tag: String, name: String, sub: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp)
            .testTag(tag),
    ) {
        RadioDot(selected = selected)
        Spacer(Modifier.size(12.dp))
        Column {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = sub,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** UI-SPEC .radio：18dp 圆环，选中 = 主色实心 + 3dp 表面色内环。 */
@Composable
private fun RadioDot(selected: Boolean) {
    Box(
        modifier = Modifier.size(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Primary, CircleShape),
            )
            Box(
                Modifier
                    .size(10.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape),
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(DotPending, CircleShape),
            )
        }
    }
}

/** 默认态预览（UI-SPEC states.P2：dcim + raw）。 */
@Preview(name = "P2 settings", widthDp = 360, heightDp = 696, showBackground = true)
@Composable
private fun SettingsPreview() {
    LunaAlbumTheme {
        SettingsScreen(
            state = SettingsUiState(),
            onPickPath = {},
            onPickStrategy = {},
        )
    }
}
