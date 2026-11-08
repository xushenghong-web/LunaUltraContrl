// Kotlin guideline compliant (android-kotlin-standard)
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.feature.motion
import com.xsh.lunamotion.core.device.MotionLink
import com.xsh.lunamotion.core.log.L
import com.xsh.lunamotion.core.protocol.GimbalAngle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Streams SET_ANGLE at 30 Hz (FR-004) from the selected attitude source
 * (二期共识 #3: headphones first, phone fallback). Also owns calibration and
 * the idle downshift: while the dead-zone holds (engine.isIdle) the loop drops
 * to IDLE_INTERVAL_MS so a resting source does not spam the camera.
 */
class MotionStreamer(
    private val scope: CoroutineScope,
    private val link: MotionLink,
    private val phoneSource: AttitudeProvider,
    private val headTrackerSource: AttitudeProvider,
) {
    private val engine = MotionEngine()
    private var streamJob: Job? = null
    private var lastLoggedYaw = Double.MAX_VALUE
    private var lastLoggedPitch = Double.MAX_VALUE
    private var lastAttYaw = Double.MAX_VALUE
    private var lastAttPitch = Double.MAX_VALUE
    private var lastIdle = false

    /** Label of the source currently in use ("耳机" / "手机"). */
    @Volatile
    var activeSourceLabel: String = phoneSource.label
        private set

    /** Gimbal pose that reads as ZERO in the UI (set at calibration/rebind). */
    @Volatile
    var homeYawDeg: Double = 0.0
        private set

    @Volatile
    var homePitchDeg: Double = 0.0
        private set

    @Volatile
    private var paused = false

    /**
     * Suspends command streaming and sensor sampling while the gimbal
     * recenters and the bias window runs. Without this the 30 Hz loop keeps
     * pushing the OLD offset target, yanking the gimbal away from center
     * between BACK_CENTER and the rebind.
     */
    fun pauseForRebind() {
        paused = true
        phoneSource.stop()
        headTrackerSource.stop()
        L.i(TAG, "stream paused for rebind")
    }

    /** Resumes streaming; the next frame snaps to the rebound zero point. */
    fun resumeFromRebind() {
        selectProvider().start() // sources were stopped by pauseForRebind
        paused = false
        L.i(TAG, "stream resumed")
    }

    /** Runs the stationary bias window (call while paused, phone held still). */
    fun runBiasWindow() {
        val provider = selectProvider()
        provider.recalibrateBias()
    }

    /** Pre-warms the attitude source (bias window) BEFORE the connection
     *  flow finishes, so streaming starts with zero wait. */
    fun warmUpSources() {
        val provider = selectProvider()
        provider.start()
        provider.recalibrateBias()
    }

    fun start() {
        if (streamJob?.isActive == true) return
        // initial provider start: activeSourceLabel already matches the phone,
        // so selectProvider() would never call start() for it — register it here
        phoneSource.start()
        streamJob = scope.launch {
            // FR-005: bind the zero point to the gimbal's current pose the
            // moment streaming begins — no initial jump. Wait out the source's
            // bias-calibration window first so the pose we bind against is stable.
            delay(phoneSource.warmupMs + WARMUP_MARGIN_MS)
            calibrateFromCamera()
            var lastFrame = System.nanoTime()
            while (isActive) {
                if (paused) {
                    delay(50)
                    continue
                }
                val now = System.nanoTime()
                val frameDtMs = (now - lastFrame) / NANOS_PER_MS
                lastFrame = now
                val provider = selectProvider()
                val attitude = provider.attitude.value
                val rawSpeed = provider.rawSpeedDegPerSec.value
                val command = engine.update(
                    now, attitude.rotation,
                    MotionEngine.Pose(attitude.yawDeg, attitude.pitchDeg),
                    rawSpeed,
                )
                link.setAngle(command.pitchDeg.toFloat(), command.yawDeg.toFloat())
                // diagnostics: log whenever attitude, speed, idle or command moves
                val attMoved = abs(attitude.yawDeg - lastAttYaw) > 0.3 ||
                    abs(attitude.pitchDeg - lastAttPitch) > 0.3
                val cmdMoved = abs(command.yawDeg - lastLoggedYaw) > 0.05 ||
                    abs(command.pitchDeg - lastLoggedPitch) > 0.05
                if (attMoved || cmdMoved || (engine.isIdle != lastIdle)) {
                    L.d(
                        TAG,
                        "att yaw=" + "%.1f".format(attitude.yawDeg) +
                            " pitch=" + "%.1f".format(attitude.pitchDeg) +
                            " raw=" + "%.1f".format(rawSpeed) +
                            " idle=" + engine.isIdle +
                            " cmd yaw=" + "%.1f".format(command.yawDeg) +
                            " pitch=" + "%.1f".format(command.pitchDeg),
                    )
                    lastAttYaw = attitude.yawDeg
                    lastAttPitch = attitude.pitchDeg
                    lastLoggedYaw = command.yawDeg
                    lastLoggedPitch = command.pitchDeg
                    lastIdle = engine.isIdle
                }
                val spentMs = (System.nanoTime() - now) / NANOS_PER_MS
                val intervalMs = if (engine.isIdle) IDLE_INTERVAL_MS else FRAME_INTERVAL_MS
                val sleepMs = intervalMs - spentMs
                delay(if (sleepMs > 0) sleepMs else 1)
                if (frameDtMs > HEAVY_LAG_MS) L.d(TAG, "frame lag ${frameDtMs}ms")
            }
        }
        L.i(TAG, "motion stream started (30Hz, source=$activeSourceLabel)")
    }

    fun stop() {
        streamJob?.cancel()
        streamJob = null
        phoneSource.stop()
        headTrackerSource.stop()
        L.i(TAG, "motion stream stopped")
    }

    /** FR-006/FR-009: rebind the offset so "phone now == gimbal at [pose]".
     *  Called after the gimbal settles and the user holds still — the ideal
     *  moment to also re-capture gyro bias. */
    fun rebind(pose: GimbalAngle) {
        val att = selectProvider().attitude.value
        L.i(
            TAG,
            "rebind: gimbal yaw=" + "%.1f".format(pose.yaw) + " pitch=" + "%.1f".format(pose.pitch) +
                " | phone yaw=" + "%.1f".format(att.yawDeg) + " pitch=" + "%.1f".format(att.pitchDeg),
        )
        calibrateOnSource(pose)
    }

    /** Picks headphones when present, falling back to the phone IMU. */
    private fun selectProvider(): AttitudeProvider {
        if (headTrackerSource.isAvailable) {
            if (activeSourceLabel != headTrackerSource.label) {
                L.i(TAG, "attitude source -> headphones")
                phoneSource.stop()
                headTrackerSource.start()
                activeSourceLabel = headTrackerSource.label
                scope.launch { calibrateFromCamera() } // source switch: re-bind zero
            }
            return headTrackerSource
        }
        if (activeSourceLabel != phoneSource.label) {
            L.i(TAG, "attitude source -> phone (head tracker absent)")
            headTrackerSource.stop()
            phoneSource.start()
            activeSourceLabel = phoneSource.label
            scope.launch { calibrateFromCamera() }
        }
        return phoneSource
    }

    private suspend fun calibrateFromCamera() {
        val pose = link.getAngle()
        calibrateOnSource(pose)
        if (pose != null) {
            L.i(TAG, "calibrated to gimbal yaw=${pose.yaw} pitch=${pose.pitch}")
        } else {
            L.w(TAG, "GET_ANGLE unavailable; identity calibration")
        }
    }

    private fun calibrateOnSource(pose: GimbalAngle?) {
        val provider = selectProvider()
        val attitude = provider.attitude.value
        val phonePose = MotionEngine.Pose(attitude.yawDeg, attitude.pitchDeg)
        if (pose != null) {
            engine.calibrate(
                attitude.rotation,
                phonePose,
                MotionEngine.Pose(pose.yaw.toDouble(), pose.pitch.toDouble()),
            )
            homeYawDeg = pose.yaw.toDouble()
            homePitchDeg = pose.pitch.toDouble()
        } else {
            // No readback (e.g. command rejected): bind identity so motion still
            // tracks relatively from zero offsets rather than not streaming at all.
            engine.calibrate(attitude.rotation, phonePose, phonePose)
            homeYawDeg = 0.0
            homePitchDeg = 0.0
        }
    }

    private companion object {
        const val TAG = "MotionStreamer"
        const val NANOS_PER_MS = 1_000_000L

        /** 30 Hz matches the session's gimbalSetInterval (33 ms, doc §Wire). */
        const val FRAME_INTERVAL_MS = 33L

        /** Idle downshift (二期共识 #2): resting source sends at ~5 Hz only. */
        const val IDLE_INTERVAL_MS = 200L
        const val HEAVY_LAG_MS = 100L
        const val WARMUP_MARGIN_MS = 300L
    }
}
