// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are documented tuning constants
// — suppress MagicNumber file-wide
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
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Hybrid attitude source (二期调参定案):
 *  - ATTITUDE: TYPE_ROTATION_VECTOR remapped per display orientation — the
 *    exact semantics shipped in phase 1 (direction verified on device),
 *    drift-free integration, instant response.
 *  - STILLNESS: TYPE_GYROSCOPE with a captured stationary bias — raw speed
 *    below the idle threshold lets MotionEngine LOCK the command, which is
 *    what suppresses the magnetometer's slow indoor drift at rest.
 *
 * The two sensors do what each is good at: rotation vector for geometry,
 * gyro for motion detection. Gyro bias is captured in a passive stationary
 * window (start warm-up / recenter flow) with a plausibility gate.
 */
class GyroGravitySource(context: Context) : AttitudeProvider {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyro: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val gravity: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)

    override val isAvailable: Boolean get() = gyro != null && gravity != null
    override val label: String get() = "手机"

    private val mutableAttitude = MutableStateFlow(AttitudeSource.Attitude(0.0, 0.0, Surface.ROTATION_0))
    override val attitude: StateFlow<AttitudeSource.Attitude> = mutableAttitude.asStateFlow()

    /** |gyro - bias| in deg/s: RAW angular speed for the motion-gated unlock. */
    private val mutableRawSpeed = MutableStateFlow(0.0)
    override val rawSpeedDegPerSec: StateFlow<Double> = mutableRawSpeed.asStateFlow()

    /** 2 s stationary warm-up window after start()/recalibrateBias(). */
    override val warmupMs: Long get() = 2000

    private val gravityFiltered = doubleArrayOf(0.0, 0.0, -1.0)
    private var yawDeg = 0.0
    private var pitchDeg = 0.0

    private val bias = DoubleArray(3)
    private var biasSamples = 0
    private var lastGyroTimestamp = 0L

    @Volatile
    private var biasWindowSamples = 0

    @Volatile
    private var biasWindowDone = false

    @Volatile
    private var biasEverValid = false

    @Volatile
    private var retryDelayUntil = 0L
    private val windowSum = DoubleArray(3)
    private var windowCount = 0
    private var windowMin = Double.MAX_VALUE
    private var windowMax = -Double.MAX_VALUE

    private var registered = false

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_GYROSCOPE -> onGyro(event)
                Sensor.TYPE_GRAVITY -> onGravity(event)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    override fun start() {
        if (registered || !isAvailable) {
            if (!isAvailable) L.w(TAG, "rotation vector/gyro sensor missing")
            return
        }
        sensorManager.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
        sensorManager.registerListener(listener, gravity, SensorManager.SENSOR_DELAY_GAME)
        registered = true
        // The bias window does NOT auto-open here: resume-after-rebind would
        // re-open it and freeze the yaw for seconds. Windows run only via
        // recalibrateBias() (warm-up / recenter flow).
        L.i(TAG, "hybrid source started")
    }

    override fun stop() {
        sensorManager.unregisterListener(listener)
        registered = false
    }

    /** Re-runs the stationary bias capture (FR-006/FR-009 support). */
    override fun recalibrateBias() {
        beginBiasWindow()
    }

    private fun beginBiasWindow() {
        biasWindowSamples = 0
        biasWindowDone = biasEverValid // once valid, windows only run on demand
        windowSum[0] = 0.0
        windowSum[1] = 0.0
        windowSum[2] = 0.0
        windowCount = 0
        biasSamples = 0
        windowMin = Double.MAX_VALUE
        windowMax = -Double.MAX_VALUE
    }

    /**
     * Head-tracker standard decomposition (pure dual-gyro integration):
     *  - YAW   integrates the gyro component around the WORLD-VERTICAL axis
     *    (w projected on gravity): arm sweep left/right, no magnetometer.
     *  - PITCH integrates the gyro component around the DEVICE ROLL axis
     *    (device X = the aim axis): wrist down/up, geometrically orthogonal
     *    to the yaw channel - pitch motion cannot move yaw.
     *  - STILLNESS (|w - bias| below threshold) freezes both integrators and
     *    trims the bias online - zero drift at rest, instant response moving.
     */
    @Suppress("ReturnCount") // stationary freeze / projection-degenerate guard
    private fun onGyro(event: SensorEvent) {
        val sample = extractGyroSample(event) ?: return
        val wx = sample[0]
        val wy = sample[1]
        val wz = sample[2]
        val dt = sample[3]

        val correctedX = wx - bias[0]
        val correctedY = wy - bias[1]
        val correctedZ = wz - bias[2]
        val correctedMag = abs(correctedX) + abs(correctedY) + abs(correctedZ)
        mutableRawSpeed.value = Math.toDegrees(correctedMag)

        // PASSIVE bias window: samples are collected while the data stream
        // keeps flowing (a freezing window made yaw dead for seconds after
        // connect/recenter). Movement aborts the window.
        if (!biasWindowDone) {
            val stillOpen = feedBiasWindow(wx, wy, wz)
            if (!stillOpen) {
                biasWindowDone = true
            }
        }

        if (correctedMag < STILL_RAD) {
            // stationary: freeze both channels, trim the bias toward drift
            if (biasWindowDone) {
                bias[0] += BIAS_ALPHA * (wx - bias[0])
                bias[1] += BIAS_ALPHA * (wy - bias[1])
                bias[2] += BIAS_ALPHA * (wz - bias[2])
            }
            publish()
            return
        }

        val gx = gravityFiltered[0]
        val gy = gravityFiltered[1]
        val gz = gravityFiltered[2]
        val norm = hypot(hypot(gx, gy), gz)
        if (norm < 1e-3) {
            publish()
            return
        }
        // YAW: rotation around the vertical axis. Theory says w on the DOWN
        // axis is positive for a right turn, but THIS DEVICE measures the
        // opposite (user-tested 2026-11-08: theoretical sign read reversed),
        // so the sign is device-calibrated: yaw -= rate.
        val yawRateRad = (correctedX * gx + correctedY * gy + correctedZ * gz) / norm
        yawDeg -= Math.toDegrees(yawRateRad * dt)
        // PITCH: rotation around the device roll axis (aim axis); wrist down
        // (top edge tipping toward the target) reads negative.
        pitchDeg += Math.toDegrees(correctedX * dt)
        publish()
    }

    /** Low-passed device-frame gravity: the yaw projection reference. */
    private fun onGravity(event: SensorEvent) {
        if (event.values.size < 3) return
        for (i in 0..2) {
            gravityFiltered[i] += GRAVITY_ALPHA * (event.values[i].toDouble() - gravityFiltered[i])
        }
    }

    private fun publish() {
        mutableAttitude.value = AttitudeSource.Attitude(yawDeg, pitchDeg, Surface.ROTATION_0)
    }

    /** Returns [wx, wy, wz, dtSec] or null when the sample carries no dt. */
    @Suppress("ReturnCount")
    private fun extractGyroSample(event: SensorEvent): DoubleArray? {
        if (event.values.size < 3) return null
        val dt = if (lastGyroTimestamp == 0L) {
            0.0 // first sample: nothing to compare yet
        } else {
            ((event.timestamp - lastGyroTimestamp) / 1e9).coerceIn(0.0, MAX_DT_SEC)
        }
        lastGyroTimestamp = event.timestamp
        if (dt <= 0.0) return null
        return doubleArrayOf(
            event.values[0].toDouble(),
            event.values[1].toDouble(),
            event.values[2].toDouble(),
            dt,
        )
    }

    /**
     * Feeds one gyro sample into the stationary bias window.
     * Returns true while the window is still open (not yet complete/aborted).
     */
    @Suppress("ReturnCount") // window open / implausible abort / done
    private fun feedBiasWindow(wx: Double, wy: Double, wz: Double): Boolean {
        windowSum[0] += wx
        windowSum[1] += wy
        windowSum[2] += wz
        windowCount++
        val mag = abs(wx) + abs(wy) + abs(wz)
        if (mag < windowMin) windowMin = mag
        if (mag > windowMax) windowMax = mag
        if (windowCount < BIAS_WINDOW_SAMPLES) return true
        val span = windowMax - windowMin
        val meanMag = (abs(windowSum[0]) + abs(windowSum[1]) + abs(windowSum[2])) /
            maxOf(windowCount, 1)
        // Plausibility gate: the captured mean must look like a drift bias,
        // not like the phone being swept around (Ace2 real bias: 0.36 rad/s).
        if (meanMag > MAX_PLAUSIBLE_BIAS_RAD) {
            L.w(
                TAG,
                String.format(
                    java.util.Locale.US,
                    "bias window implausible (mean %.3f rad/s), discarding",
                    meanMag,
                ),
            )
            biasWindowDone = true
            if (!biasEverValid) {
                // still warming up: retry shortly until a clean window lands
                retryDelayUntil = System.nanoTime() + RETRY_DELAY_MS * 1_000_000
                biasWindowDone = false
            }
            windowMin = Double.MAX_VALUE
            windowMax = -Double.MAX_VALUE
            return false
        }
        bias[0] = windowSum[0] / windowCount
        bias[1] = windowSum[1] / windowCount
        bias[2] = windowSum[2] / windowCount
        biasSamples = BIAS_WARMUP
        biasEverValid = true
        L.i(
            TAG,
            "bias window done: " +
                String.format(
                    java.util.Locale.US,
                    "%.4f %.4f %.4f rad/s (span %.3f)",
                    bias[0], bias[1], bias[2], span,
                ),
        )
        windowMin = Double.MAX_VALUE
        windowMax = -Double.MAX_VALUE
        return false
    }

    private companion object {
        const val TAG = "GyroGravitySrc"
        const val MATRIX_SIZE = 9

        /** Calibration window = this many gyro samples (~2-3 s at game rate). */
        const val BIAS_WINDOW_SAMPLES = 400

        /** A captured "bias" larger than this means the phone was swept.
         *  Ace2 measured real bias: 0.36 rad/s (20.6 deg/s) — the gate must
         *  accept it and only reject violent motion. */
        const val MAX_PLAUSIBLE_BIAS_RAD = 0.6 // ~34 deg/s

        /** Retry delay after an implausible window (warm-up keeps trying). */
        const val RETRY_DELAY_MS = 3_000L

        /** Bias EMA factor (post-window thermal-drift trimming). */
        const val BIAS_ALPHA = 0.02

        /** Gravity low-pass factor per sample (game rate ~50 Hz). */
        const val GRAVITY_ALPHA = 0.15

        /** Bias-corrected magnitude below this freezes both integrators. */
        const val STILL_RAD = 0.017

        /** Bias considered warm after this many stationary samples. */
        const val BIAS_WARMUP = 100

        const val MAX_DT_SEC = 0.25
    }
}
