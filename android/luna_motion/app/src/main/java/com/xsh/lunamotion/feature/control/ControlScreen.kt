// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunamotion.feature.control
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.xsh.lunamotion.R
import com.xsh.lunamotion.core.device.ControlState
import com.xsh.lunamotion.core.device.GimbalTarget
import com.xsh.lunamotion.core.ui.TestTags
import com.xsh.lunamotion.core.ui.theme.Accent
import com.xsh.lunamotion.core.ui.theme.LunaMotionTheme
import com.xsh.lunamotion.core.ui.theme.OnPrimary
import com.xsh.lunamotion.core.ui.theme.Primary
import com.xsh.lunamotion.core.ui.theme.RecDark
import com.xsh.lunamotion.core.ui.theme.RecPillBg
import com.xsh.lunamotion.core.ui.theme.RecPillText
import com.xsh.lunamotion.core.ui.theme.RecText
import java.util.Locale

/**
 * P2 体感控制页（UI-SPEC page_P2 一比一）：状态条 + 角度卡 + 2×2 按钮区 +
 * 断线遮罩。[onStartMotion]/[onStopMotion] 由页面进出走驱动 30Hz 体感流。
 */
@Composable
fun ControlScreen(
    state: ControlUiState,
    formattedTime: String,
    onRecenter: () -> Unit,
    onRecalibrate: () -> Unit,
    onPhoto: () -> Unit,
    onRecordToggle: () -> Unit,
    onStartMotion: () -> Unit,
    onStopMotion: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ControlContent(
        state, formattedTime, onRecenter, onRecalibrate, onPhoto, onRecordToggle,
        onStartMotion, onStopMotion, modifier,
    )
}

@Composable
fun ControlContent(
    state: ControlUiState,
    formattedTime: String,
    onRecenter: () -> Unit,
    onRecalibrate: () -> Unit,
    onPhoto: () -> Unit,
    onRecordToggle: () -> Unit,
    onStartMotion: () -> Unit,
    onStopMotion: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // latest-lambda pattern: the restarting effect must not capture stale params
    val startMotionLatest by rememberUpdatedState(onStartMotion)
    val stopMotionLatest by rememberUpdatedState(onStopMotion)
    DisposableEffect(state.connected) {
        startMotionLatest()
        onDispose { stopMotionLatest() }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag(TestTags.PAGE_P2),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // landscape: viewport is too short for card+grid — scroll to reach
            // them; top-aligned (Center+scroll misplaces content on tall screens)
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(24.dp))
                StatusRow(state, formattedTime)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AngleCard(state)
                    Spacer(Modifier.height(16.dp))
                    ButtonGrid(state, onRecenter, onRecalibrate, onPhoto, onRecordToggle)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.gesture_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(TestTags.GESTURE_HINT),
                    )
                }
            }
        }
        if (state.offline) {
            OfflineOverlay()
        }
    }
}

@Composable
private fun StatusRow(state: ControlUiState, formattedTime: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Box(
            Modifier
                .size(8.dp)
                .background(if (state.connected) Primary else MaterialTheme.colorScheme.error, CircleShape)
                .testTag(TestTags.LINK_DOT),
        )
        Spacer(Modifier.size(8.dp))
        Text(
            text = if (state.connected) {
                stringResource(R.string.link_connected)
            } else {
                stringResource(R.string.link_reconnecting)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(TestTags.LINK_TEXT),
        )
        Spacer(Modifier.size(10.dp))
        Text(
            text = state.control.firmware,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(TestTags.FW_TEXT),
        )
        if (state.control.sourceLabel.isNotEmpty()) {
            Spacer(Modifier.size(10.dp))
            Text(
                text = state.control.sourceLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(TestTags.SOURCE_LABEL),
            )
        }
        Spacer(Modifier.weight(1f))
        if (state.control.recording) {
            RecPill(formattedTime)
        }
    }
}

@Composable
private fun RecPill(formattedTime: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(RecPillBg, RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .testTag(TestTags.REC_PILL),
    ) {
        Box(Modifier.size(7.dp).background(MaterialTheme.colorScheme.error, CircleShape))
        Spacer(Modifier.size(5.dp))
        Text(
            text = stringResource(R.string.rec_pill_prefix) + formattedTime,
            style = MaterialTheme.typography.bodySmall,
            color = RecPillText,
            modifier = Modifier.testTag(TestTags.REC_TIME),
        )
    }
}

@Composable
private fun AngleCard(state: ControlUiState) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(TestTags.ANGLE_CARD),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(vertical = 22.dp, horizontal = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.label_yaw),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(TestTags.LABEL_YAW),
            )
            Text(
                text = formatAngle(state.target.yawDeg),
                style = com.xsh.lunamotion.core.ui.theme.AngleNumberStyle,
                color = Primary,
                modifier = Modifier.testTag(TestTags.ANGLE_YAW),
            )
            Spacer(
                Modifier
                    .padding(vertical = 10.dp)
                    .height(1.dp)
                    .fillMaxWidth(0.16f)
                    .background(MaterialTheme.colorScheme.outline),
            )
            Text(
                text = stringResource(R.string.label_pitch),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(TestTags.LABEL_PITCH),
            )
            Text(
                text = formatAngle(state.target.pitchDeg),
                style = com.xsh.lunamotion.core.ui.theme.AngleNumberStyle,
                color = Accent,
                modifier = Modifier.testTag(TestTags.ANGLE_PITCH),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.calib_hint_calibrated),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(TestTags.CALIB_HINT),
            )
        }
    }
}

private fun formatAngle(value: Float): String = String.format(Locale.US, "%.1f°", value)

@Composable
private fun ButtonGrid(
    state: ControlUiState,
    onRecenter: () -> Unit,
    onRecalibrate: () -> Unit,
    onPhoto: () -> Unit,
    onRecordToggle: () -> Unit,
) {
    val enabled = state.connected
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GridButton(
                label = stringResource(R.string.btn_recenter), tag = TestTags.BTN_RECENTER,
                enabled = enabled, container = MaterialTheme.colorScheme.surface,
                content = MaterialTheme.colorScheme.onSurface, border = true, onClick = onRecenter,
                modifier = Modifier.weight(1f),
            )
            GridButton(
                label = stringResource(R.string.btn_recalib), tag = TestTags.BTN_RECALIB,
                enabled = enabled, container = MaterialTheme.colorScheme.surface,
                content = MaterialTheme.colorScheme.onSurface, border = true, onClick = onRecalibrate,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GridButton(
                label = stringResource(R.string.btn_photo), tag = TestTags.BTN_PHOTO,
                enabled = enabled, container = Accent, content = OnPrimary,
                onClick = onPhoto, modifier = Modifier.weight(1f),
            )
            RecordButton(state, enabled, onRecordToggle, Modifier.weight(1f))
        }
    }
}

@Composable
private fun RecordButton(
    state: ControlUiState,
    enabled: Boolean,
    onRecordToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val recording = state.control.recording
    Button(
        onClick = onRecordToggle,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (recording) RecDark else MaterialTheme.colorScheme.error,
            contentColor = if (recording) RecText else Color.White,
            disabledContainerColor = MaterialTheme.colorScheme.surface,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        modifier = modifier
            .height(62.dp)
            .testTag(TestTags.BTN_RECORD),
    ) {
        Text(
            text = if (recording) {
                stringResource(R.string.btn_record_stop)
            } else {
                stringResource(R.string.btn_record_start)
            },
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
private fun GridButton(
    label: String,
    tag: String,
    enabled: Boolean,
    container: Color,
    content: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    border: Boolean = false,
) {
    if (border) {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = container, contentColor = content,
                disabledContainerColor = MaterialTheme.colorScheme.surface,
                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            modifier = modifier.height(62.dp).testTag(tag),
        ) {
            Text(text = label, style = MaterialTheme.typography.titleMedium)
        }
    } else {
        Button(
            onClick = onClick,
            enabled = enabled,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = container, contentColor = content,
                disabledContainerColor = MaterialTheme.colorScheme.surface,
                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            modifier = modifier.height(62.dp).testTag(tag),
        ) {
            Text(text = label, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun OfflineOverlay() {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xD2060A0E))
            .testTag(TestTags.OFFLINE_OVERLAY),
    ) {
        Text(
            text = stringResource(R.string.offline_overlay),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
    }
}

/** 默认态预览（UI-SPEC states.P2：yaw -32.5 / pitch 10.2 / 未录制）。 */
@Preview(name = "P2 connected", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun ControlConnectedPreview() {
    LunaMotionTheme {
        ControlContent(
            ControlUiState(
                control = ControlState(firmware = "fw v1.1.22"),
                target = GimbalTarget(-32.5f, 10.2f),
            ),
            formattedTime = "00:37",
            onRecenter = {}, onRecalibrate = {}, onPhoto = {}, onRecordToggle = {},
            onStartMotion = {}, onStopMotion = {},
        )
    }
}

/** 边界态预览（录制中 + 断线遮罩）。 */
@Preview(name = "P2 offline+rec", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun ControlOfflinePreview() {
    LunaMotionTheme {
        ControlContent(
            ControlUiState(
                control = ControlState(firmware = "fw v1.1.22", recording = true, seconds = 37),
                target = GimbalTarget(0f, 0f),
                phase = com.xsh.lunamotion.core.device.AppPhase.Reconnecting,
            ),
            formattedTime = "00:37",
            onRecenter = {}, onRecalibrate = {}, onPhoto = {}, onRecordToggle = {},
            onStartMotion = {}, onStopMotion = {},
        )
    }
}
