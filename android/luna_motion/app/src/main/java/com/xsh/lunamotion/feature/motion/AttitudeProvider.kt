// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunamotion.feature.motion
import kotlinx.coroutines.flow.StateFlow

/**
 * Common interface for attitude sources (二期共识 #3): the phone IMU
 * ([AttitudeSource]) and the paired Sony headphones' head tracker
 * ([HeadTrackerSource]). The streamer consumes whichever provider the
 * selector picks; switching sources re-calibrates the zero point.
 */
interface AttitudeProvider {
    /** True when this source can currently produce attitude samples. */
    val isAvailable: Boolean

    /** Short user-visible label for the P2 status row ("手机" / "耳机"). */
    val label: String

    /** Milliseconds of stationary warm-up this source needs after start()
     *  before its readings are stable (0 when none). */
    val warmupMs: Long
        get() = 0

    /** Re-estimates sensor drift while the user holds the source still. */
    fun recalibrateBias() = Unit

    fun start()

    fun stop()

    val attitude: StateFlow<AttitudeSource.Attitude>

    /** RAW sensor angular speed (deg/s) for the motion-gated unlock.
     *  Must be pre-integration so integrated drift cannot self-unlock. */
    val rawSpeedDegPerSec: StateFlow<Double>
        get() = kotlinx.coroutines.flow.MutableStateFlow(0.0)
}
