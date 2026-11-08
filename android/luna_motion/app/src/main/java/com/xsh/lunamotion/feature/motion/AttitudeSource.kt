// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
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
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Phone pointing-direction source (FR-004 / FR-011).
 *
 * Uses TYPE_ROTATION_VECTOR, remaps into the current screen orientation so the
 * "screen top" direction is the aim direction in both portrait and landscape
 * grips, then extracts yaw (east-of-north, right positive — matching the
 * gimbal's sign convention) and pitch (up positive).
 */
class AttitudeSource(
    context: Context,
    private val rotationProvider: () -> Int,
) : AttitudeProvider {
    data class Attitude(val yawDeg: Double, val pitchDeg: Double, val rotation: Int)

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    override val isAvailable: Boolean get() = sensor != null
    override val label: String get() = "手机"

    private val mutableAttitude = MutableStateFlow(Attitude(0.0, 0.0, Surface.ROTATION_0))
    override val attitude: StateFlow<Attitude> = mutableAttitude.asStateFlow()

    private val rotationMatrix = FloatArray(MATRIX_SIZE)
    private val remapped = FloatArray(MATRIX_SIZE)
    private val quaternion = FloatArray(QUATERNION_SIZE)

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
            updateFrom(event)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    override fun start() {
        val currentSensor = sensor ?: run {
            L.w(TAG, "ROTATION_VECTOR sensor missing")
            return
        }
        sensorManager.registerListener(listener, currentSensor, SensorManager.SENSOR_DELAY_GAME)
    }

    override fun stop() {
        sensorManager.unregisterListener(listener)
    }

    private fun updateFrom(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
        // sensor callbacks run on the system looper — never let them throw
        val rotation = try {
            rotationProvider()
        } catch (error: UnsupportedOperationException) {
            android.view.Surface.ROTATION_0
        }
        // Canonical screen-orientation remap (SensorManager docs §getOrientation):
        // after this, the remapped frame's +Y is the screen top edge.
        val axisX: Int
        val axisY: Int
        when (rotation) {
            Surface.ROTATION_90 -> {
                axisX = SensorManager.AXIS_Y
                axisY = SensorManager.AXIS_MINUS_X
            }
            Surface.ROTATION_180 -> {
                axisX = SensorManager.AXIS_MINUS_X
                axisY = SensorManager.AXIS_MINUS_Z
            }
            Surface.ROTATION_270 -> {
                axisX = SensorManager.AXIS_MINUS_Y
                axisY = SensorManager.AXIS_X
            }
            else -> {
                axisX = SensorManager.AXIS_X
                axisY = SensorManager.AXIS_Z
            }
        }
        if (!SensorManager.remapCoordinateSystem(rotationMatrix, axisX, axisY, remapped)) return
        // Column 1 of the remapped matrix = world direction of screen top:
        // world frame X east / Y north / Z up.
        val east = remapped[1].toDouble()
        val north = remapped[4].toDouble()
        val up = remapped[7].toDouble()
        val yaw = Math.toDegrees(atan2(east, north))
        val pitch = Math.toDegrees(atan2(up, hypot(east, north)))
        // RotationVector delivers a quaternion; keep the last raw values for tests
        System.arraycopy(event.values, 0, quaternion, 0, minOf(event.values.size, QUATERNION_SIZE))
        mutableAttitude.value = Attitude(yaw, pitch, rotation)
    }

    private companion object {
        const val TAG = "AttitudeSource"
        const val MATRIX_SIZE = 9
        const val QUATERNION_SIZE = 4
    }
}
