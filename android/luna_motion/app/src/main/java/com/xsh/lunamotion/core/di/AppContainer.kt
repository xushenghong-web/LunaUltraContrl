// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunamotion.core.di
import android.app.Application
import com.xsh.lunamotion.core.device.CameraGateway
import com.xsh.lunamotion.core.device.MockCameraRepository
import com.xsh.lunamotion.core.device.RealCameraRepository
import com.xsh.lunamotion.core.log.L
import com.xsh.lunamotion.core.prefs.IdentityStore
import com.xsh.lunamotion.core.wifi.WifiLink
import com.xsh.lunamotion.feature.motion.GyroGravitySource
import com.xsh.lunamotion.feature.motion.HeadTrackerSource
import com.xsh.lunamotion.feature.motion.MotionStreamer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/**
 * Composition root: every long-lived dependency is created here, lazily,
 * exactly once. Screens obtain ViewModels through factories that read from
 * this container; nothing below the UI layer calls `new` on a repository.
 */
class AppContainer(
    /** Application context for transports that need one (BLE, Wi-Fi, sensors). */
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

    // phone attitude: gyro-integrated yaw + gravity pitch (heading-stable;
    // ROTATION_VECTOR's magnetometer-referenced yaw drifts indoors)
    private val attitudeSource by lazy { GyroGravitySource(app) }
    private val headTrackerSource by lazy { HeadTrackerSource(app) }

    val gateway: CameraGateway by lazy {
        if (mockMode) {
            L.i(TAG, "mock gateway active (aad_mock) with live IMU for tuning")
            MockCameraRepository(appScope).also { mock ->
                mock.motionStreamer = MotionStreamer(appScope, mock, attitudeSource, headTrackerSource)
            }
        } else {
            RealCameraRepository(app, appScope, Dispatchers.IO, identityStore, wifiLink)
                .also { repo ->
                    repo.motionStreamer = MotionStreamer(appScope, repo, attitudeSource, headTrackerSource)
                }
        }
    }

    private companion object {
        const val TAG = "AppContainer"
    }
}
