// Kotlin guideline compliant (android-kotlin-standard)
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.feature.motion
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import com.xsh.lunamotion.core.log.L
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Sony headphone IMU via the Android Head Tracker HID profile (二期共识 #1).
 *
 * After the headphones pair with the phone, the system exposes their head
 * pose as a TYPE_HEAD_TRACKER sensor (Android 12+); no HID parsing is needed.
 * The sensor reports a head-to-world quaternion; we extract yaw (right
 * positive) and pitch (up positive) to match the gimbal convention.
 *
 * When the profile is absent (unsupported ROM, headphones not connected),
 * [isAvailable] stays false and the selector falls back to the phone IMU.
 */
class HeadTrackerSource(context: Context) : AttitudeProvider {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    /** TYPE_HEAD_TRACKER (34, API 31+); null when the ROM lacks the profile. */
    private val sensor: Sensor? = sensorManager.getDefaultSensor(SENSOR_TYPE_HEAD_TRACKER)

    override val isAvailable: Boolean get() = sensor != null
    override val label: String get() = "耳机"

    private val mutableAttitude = MutableStateFlow(AttitudeSource.Attitude(0.0, 0.0, Surface.ROTATION_0))
    override val attitude: StateFlow<AttitudeSource.Attitude> = mutableAttitude.asStateFlow()

    private val mutableRawSpeed = MutableStateFlow(0.0)
    override val rawSpeedDegPerSec: StateFlow<Double> = mutableRawSpeed.asStateFlow()

    private var lastTimestamp = 0L

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != SENSOR_TYPE_HEAD_TRACKER) return
            updateFrom(event)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    override fun start() {
        val currentSensor = sensor ?: run {
            L.w(TAG, "TYPE_HEAD_TRACKER sensor absent on this ROM")
            return
        }
        sensorManager.registerListener(listener, currentSensor, SensorManager.SENSOR_DELAY_GAME)
        L.i(TAG, "head tracker source started")
    }

    override fun stop() {
        sensorManager.unregisterListener(listener)
    }

    /** values = quaternion [x, y, z, w] (Android sensor convention). */
    private fun updateFrom(event: SensorEvent) {
        if (event.values.size < QUATERNION_SIZE) return
        val x = event.values[0].toDouble()
        val y = event.values[1].toDouble()
        val z = event.values[2].toDouble()
        val w = event.values[3].toDouble()
        // yaw/pitch of the head-to-world quaternion; asin argument clamped
        // against rounding overshoot
        val yaw = Math.toDegrees(atan2(2.0 * (w * z + x * y), 1.0 - 2.0 * (y * y + z * z)))
        val sinPitch = (2.0 * (w * y - z * x)).coerceIn(-1.0, 1.0)
        val pitch = Math.toDegrees(kotlin.math.asin(sinPitch))
        val prev = mutableAttitude.value
        val dt = (System.nanoTime() - lastTimestamp) / 1e9
        if (dt > 0.005) {
            val dYaw = MotionEngine.shortestArc(yaw - prev.yawDeg)
            val dPitch = pitch - prev.pitchDeg
            mutableRawSpeed.value = kotlin.math.hypot(dYaw, dPitch) / dt
            lastTimestamp = System.nanoTime()
        }
        mutableAttitude.value = AttitudeSource.Attitude(yaw, pitch, Surface.ROTATION_0)
    }

    private companion object {
        const val TAG = "HeadTrackerSource"
        const val SENSOR_TYPE_HEAD_TRACKER = 34
        const val QUATERNION_SIZE = 4
    }
}
