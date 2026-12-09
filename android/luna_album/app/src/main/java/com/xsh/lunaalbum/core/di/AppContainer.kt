// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.di
import android.app.Application
import com.xsh.lunaalbum.core.device.CameraGateway
import com.xsh.lunaalbum.core.device.MockCameraRepository
import com.xsh.lunaalbum.core.device.RealCameraRepository
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.media.MediaMediator
import com.xsh.lunaalbum.core.media.MockMediaMediator
import com.xsh.lunaalbum.core.media.RealMediaMediator
import com.xsh.lunaalbum.core.prefs.IdentityStore
import com.xsh.lunaalbum.core.wifi.WifiLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/**
 * Composition root: every long-lived dependency is created here, lazily,
 * exactly once. Screens obtain ViewModels through factories that read from
 * this container; nothing below the UI layer calls `new` on a repository.
 */
class AppContainer(
    /** Application context for transports that need one (BLE, Wi-Fi). */
    val app: Application,
    /** Application-wide scope for work that outlives any single screen. */
    val appScope: CoroutineScope,
) {

    // Mock switch for interaction TCs (`am start --ez aad_mock true`, debug
    // only). Must be set BEFORE the first [gateway] access (MainActivity.onCreate).
    @Volatile
    var mockMode: Boolean = false

    val identityStore by lazy { IdentityStore(app) }
    private val wifiLink by lazy { WifiLink(app) }

    /** Settings persistence (download path / strategy, FR-017). */
    val settingsStore by lazy { SettingsStore(app) }

    val gateway: CameraGateway by lazy {
        if (mockMode) {
            L.i(TAG, "mock gateway active (aad_mock)")
            MockCameraRepository(appScope)
        } else {
            RealCameraRepository(app, appScope, Dispatchers.IO, identityStore, wifiLink)
        }
    }

    /** Media layer twin of the gateway: mock script vs cmd38/HTTP + MediaStore. */
    val mediaMediator: MediaMediator by lazy {
        if (mockMode) {
            MockMediaMediator(appScope)
        } else {
            RealMediaMediator(app, gateway, settingsStore, appScope, Dispatchers.IO)
        }
    }

    private companion object {
        const val TAG = "AppContainer"
    }
}
