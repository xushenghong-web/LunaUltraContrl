// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.connect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.xsh.lunaalbum.R
import com.xsh.lunaalbum.core.device.AppPhase
import com.xsh.lunaalbum.core.device.FailureKeys
import com.xsh.lunaalbum.core.device.ProvisionSteps
import com.xsh.lunaalbum.core.device.StepState
import com.xsh.lunaalbum.core.ui.TestTags
import com.xsh.lunaalbum.core.ui.theme.DotPending
import com.xsh.lunaalbum.core.ui.theme.LunaAlbumTheme
import com.xsh.lunaalbum.core.ui.theme.Primary

/**
 * P1 相册 Tab 的连接卡片区（UI-SPEC conn-area 一比一，R1.2 布局）：标题 +
 * 设备卡 + 五步引导卡可滚动；提示与开始连接按钮固定在底部动作区
 * （Tab 上方，按钮高度 50dp 与工具行 chip 一致）。[onConnect] 前由 Activity
 * 完成蓝牙/定位权限请求（FR-001）。
 */
@Composable
fun ConnectScreen(state: ConnectUiState, onConnect: () -> Unit, modifier: Modifier = Modifier) {
    ConnectContent(
        state = state,
        onConnect = onConnect,
        modifier = modifier,
    )
}

@Composable
fun ConnectContent(state: ConnectUiState, onConnect: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Text(
            text = stringResource(R.string.conn_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag(TestTags.CONN_TITLE),
        )
        Column(
            modifier = Modifier
                .weight(WEIGHT_FILL)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DeviceCard()
            StepsCard(state.steps)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ErrorText(state)
            Hint()
            ConnectButton(state, onConnect)
        }
    }
}

@Composable
private fun DeviceCard() {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(TestTags.DEVICE_CARD),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.device_name),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag(TestTags.DEVICE_NAME),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.device_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(TestTags.DEVICE_SUB),
            )
        }
    }
}

@Composable
private fun StepsCard(steps: ProvisionSteps) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(TestTags.STEPS_CARD),
    ) {
        Column(Modifier.padding(vertical = 8.dp, horizontal = 2.dp)) {
            StepRow(TestTags.STEP_1, stringResource(R.string.step_scan), steps.s1)
            StepRow(TestTags.STEP_2, stringResource(R.string.step_keyx), steps.s2)
            StepRow(TestTags.STEP_3, stringResource(R.string.step_confirm), steps.s3)
            StepRow(TestTags.STEP_4, stringResource(R.string.step_wifi), steps.s4)
            StepRow(TestTags.STEP_5, stringResource(R.string.step_tcp), steps.s5)
        }
    }
}

@Composable
private fun StepRow(tag: String, name: String, state: StepState) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 9.dp)
            .testTag(tag),
    ) {
        Box(
            Modifier
                .size(14.dp)
                .background(stepColor(state), CircleShape),
        )
        Spacer(Modifier.size(12.dp))
        Text(
            text = name,
            style = MaterialTheme.typography.bodyMedium,
            color = if (state == StepState.Done) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

private fun stepColor(state: StepState): Color = when (state) {
    StepState.Pending -> DotPending
    StepState.Active, StepState.Done -> Primary
}

@Composable
private fun ConnectButton(state: ConnectUiState, onConnect: () -> Unit) {
    val label = when {
        state.connecting -> stringResource(R.string.btn_connect_running)
        state.phase == AppPhase.Failed -> stringResource(R.string.btn_connect_retry)
        else -> stringResource(R.string.btn_connect_start)
    }
    Button(
        onClick = onConnect,
        enabled = !state.connecting,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(BUTTON_HEIGHT)
            .testTag(TestTags.BTN_CONNECT),
    ) {
        Text(text = label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun ErrorText(state: ConnectUiState) {
    val key = state.steps.errorKey ?: return
    Text(
        text = errorText(key),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(TestTags.CONN_ERROR),
    )
}

@Composable
private fun errorText(key: String): String = when (key) {
    FailureKeys.BLE_SCAN -> stringResource(R.string.err_ble_scan)
    FailureKeys.KEY_EXCHANGE -> stringResource(R.string.err_key_exchange)
    FailureKeys.AUTH_REJECTED -> stringResource(R.string.err_auth_rejected)
    FailureKeys.NO_CREDENTIALS -> stringResource(R.string.err_no_credentials)
    FailureKeys.WIFI_CONNECT -> stringResource(R.string.err_wifi_connect)
    FailureKeys.TCP_CONNECT -> stringResource(R.string.err_tcp_connect)
    FailureKeys.PERMISSION -> stringResource(R.string.err_permission)
    FailureKeys.NEED_CONFIRM -> stringResource(R.string.err_need_confirm)
    FailureKeys.VPN_ACTIVE -> stringResource(R.string.err_vpn_active)
    FailureKeys.RECONNECT_TIMEOUT -> stringResource(R.string.err_reconnect_timeout)
    else -> stringResource(R.string.err_ble_gatt)
}

@Composable
private fun Hint() {
    Text(
        text = stringResource(R.string.conn_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(TestTags.CONN_HINT),
    )
}

/** 空态预览（默认 idle 态，UI-SPEC states.P1）。 */
@Preview(name = "P1 idle", widthDp = 360, heightDp = 696, showBackground = true)
@Composable
private fun ConnectIdlePreview() {
    LunaAlbumTheme {
        ConnectContent(ConnectUiState(), onConnect = {})
    }
}

/** 异常态预览（失败 + 重新连接）。 */
@Preview(name = "P1 failed", widthDp = 360, heightDp = 696, showBackground = true)
@Composable
private fun ConnectFailedPreview() {
    LunaAlbumTheme {
        ConnectContent(
            ConnectUiState(
                steps = ProvisionSteps(
                    s1 = StepState.Active, connecting = false,
                    errorKey = FailureKeys.BLE_SCAN,
                ),
                phase = AppPhase.Failed,
            ),
            onConnect = {},
        )
    }
}

private const val WEIGHT_FILL = 1f
private val BUTTON_HEIGHT = 50.dp
