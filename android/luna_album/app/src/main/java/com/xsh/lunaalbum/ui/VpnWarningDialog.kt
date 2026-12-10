// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.xsh.lunaalbum.R
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.ui.TestTags
import com.xsh.lunaalbum.core.wifi.VpnCheck

/** Conditionally renders [VpnWarningDialog] and routes "open settings" to system VPN UI. */
@Composable
fun VpnWarningHost(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!visible) return
    val context = androidx.compose.ui.platform.LocalContext.current
    VpnWarningDialog(
        onOpenSettings = { dismissAndOpenVpn(context, onDismiss) },
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

/** Blocking prompt shown before camera connect when an active VPN is detected. */
@Composable
fun VpnWarningDialog(
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag(TestTags.VPN_DIALOG),
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = stringResource(R.string.dlg_vpn_title),
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.dlg_vpn_text),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onOpenSettings,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.primary,
                ),
                modifier = Modifier.testTag(TestTags.BTN_VPN_SETTINGS),
            ) {
                Text(stringResource(R.string.dlg_vpn_open_settings))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(TestTags.BTN_VPN_OK),
            ) {
                Text(stringResource(R.string.dlg_vpn_ok))
            }
        },
    )
}

/** Closes the dialog and launches system VPN settings so the user can turn VPN off in one tap. */
fun dismissAndOpenVpn(context: Context, onDismiss: () -> Unit) {
    onDismiss()
    val intent = Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }.onFailure { error ->
        L.w("VpnWarningDialog", "unable to open VPN settings: ${error.message}")
    }
}

/** Runs [proceed] unless a real VPN tunnel is active, in which case [onVpnBlocked] fires. */
fun guardAgainstVpn(
    context: Context,
    mockMode: Boolean,
    onVpnBlocked: () -> Unit,
    proceed: () -> Unit,
) {
    if (!mockMode && VpnCheck.isVpnActive(context)) {
        L.w("AppRoot", "camera connect blocked: VPN is active")
        onVpnBlocked()
    } else {
        proceed()
    }
}
