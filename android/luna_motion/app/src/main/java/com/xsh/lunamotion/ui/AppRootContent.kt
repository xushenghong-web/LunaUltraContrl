// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunamotion.ui
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.xsh.lunamotion.R
import com.xsh.lunamotion.core.device.AppPhase
import com.xsh.lunamotion.core.device.CameraNotice
import com.xsh.lunamotion.core.di.AppContainer
import com.xsh.lunamotion.core.log.L
import com.xsh.lunamotion.feature.connect.ConnectScreen
import com.xsh.lunamotion.feature.connect.ConnectViewModel
import com.xsh.lunamotion.feature.control.ControlScreen
import com.xsh.lunamotion.feature.control.ControlViewModel

/**
 * Page host: P1 connect flow ↔ P2 control, plus the snackbar that renders
 * one-shot [CameraNotice]s (UI-SPEC `toast` actions). Breadcrumbs mirror the
 * prototype engine format (`<el> <on>` / `page <P>`).
 */
@Composable
fun AppRootContent(
    container: AppContainer,
    ensurePermissions: (onGranted: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    connectViewModel: ConnectViewModel = viewModel(
        factory = remember {
            viewModelFactory { initializer { ConnectViewModel(container.gateway) } }
        },
    ),
    controlViewModel: ControlViewModel = viewModel(
        factory = remember {
            viewModelFactory { initializer { ControlViewModel(container.gateway) } }
        },
    ),
) {
    val connectState by connectViewModel.uiState.collectAsStateWithLifecycle()
    val showControl = connectState.phase == AppPhase.Connected ||
        connectState.phase == AppPhase.Reconnecting
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val noticeMessages = remember {
        mapOf(
            CameraNotice.PhotoTaken to R.string.toast_photo_done,
            CameraNotice.Recentered to R.string.toast_recenter_done,
            CameraNotice.Recalibrated to R.string.toast_recalib_done,
            CameraNotice.RecordStarted to R.string.toast_record_started,
            CameraNotice.RecordStopped to R.string.toast_record_stopped,
        )
    }

    LaunchedEffect(showControl) { L.breadcrumb("page ${if (showControl) "P2" else "P1"}") }

    LaunchedEffect(Unit) {
        controlViewModel.notices.collect { notice ->
            val resId = noticeMessages[notice] ?: return@collect
            snackbar.showSnackbar(context.getString(resId))
        }
    }

    Box(modifier) {
        if (showControl) {
            val state by controlViewModel.uiState.collectAsStateWithLifecycle()
            ControlScreen(
                state = state,
                formattedTime = controlViewModel.formatSeconds(state.control.seconds),
                onRecenter = {
                    L.breadcrumb("btn_recenter click")
                    controlViewModel.onRecenter()
                },
                onRecalibrate = {
                    L.breadcrumb("btn_recalib click")
                    controlViewModel.onRecalibrate()
                },
                onPhoto = {
                    L.breadcrumb("btn_photo click")
                    controlViewModel.onPhoto()
                },
                onRecordToggle = {
                    L.breadcrumb("btn_record click")
                    controlViewModel.onRecordToggle()
                },
                onStartMotion = { controlViewModel.onStartMotion() },
                onStopMotion = { controlViewModel.onStopMotion() },
            )
        } else {
            ConnectScreen(
                state = connectState,
                onConnect = {
                    L.breadcrumb("btn_connect click")
                    ensurePermissions { connectViewModel.onConnect() }
                },
            )
        }
        SnackbarHost(hostState = snackbar)
    }
}
