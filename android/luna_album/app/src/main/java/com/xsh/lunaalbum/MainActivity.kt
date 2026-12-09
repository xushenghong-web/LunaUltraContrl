// Kotlin guideline compliant (android-kotlin-standard)
@file:OptIn(ExperimentalComposeUiApi::class)

package com.xsh.lunaalbum
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.content.ContextCompat
import com.xsh.lunaalbum.core.di.AppContainer
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.ui.theme.LunaAlbumTheme
import com.xsh.lunaalbum.ui.AppRootContent

class MainActivity : ComponentActivity() {

    private var pendingOnGranted: (() -> Unit)? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val granted = grants.values.all { it }
            val callback = pendingOnGranted
            pendingOnGranted = null
            if (granted) callback?.invoke()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // aad_mock: UI-SPEC oracle mode for interaction TCs (html-to-compose §7);
        // must be set before the first gateway access (lazy init).
        val container = (application as LunaApplication).container
        container.mockMode = intent.getBooleanExtra(MOCK_EXTRA, false)
        // debug onboarding: seed a desktop-tool-authorized UUID once
        intent.getStringExtra(SEED_IDENTITY_EXTRA)?.let { seed: String ->
            container.identityStore.seedIdentity(seed)
            L.i(TAG, "identity seeded from intent extra")
        }
        // Dark app, transparent bars; edge-to-edge mandatory at targetSdk 35
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
        )
        setContent {
            LunaAlbumTheme {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { testTagsAsResourceId = true },
                ) {
                    AppRoot(
                        container = (application as LunaApplication).container,
                        ensurePermissions = ::ensurePermissions,
                    )
                }
            }
        }
    }

    /** Runs [onGranted] immediately when permissions are in, else asks first. */
    private fun ensurePermissions(onGranted: () -> Unit) {
        val allGranted = requiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        if (allGranted) {
            onGranted()
        } else {
            pendingOnGranted = onGranted
            permissionLauncher.launch(requiredPermissions())
        }
    }

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION,
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private companion object {
        const val TAG = "MainActivity"
        const val MOCK_EXTRA = "aad_mock"
        const val SEED_IDENTITY_EXTRA = "seed_identity"
    }
}

/** Album/settings tab switching is local UI state (≤4 pages → state switch);
 *  ViewModel acquisition lives in AppRootContent's default parameters
 *  (compose-rules ViewModel guidance) and screens receive state + callbacks. */
@Composable
fun AppRoot(
    container: AppContainer,
    ensurePermissions: (onGranted: () -> Unit) -> Unit,
) {
    AppRootContent(container = container, ensurePermissions = ensurePermissions)
}
