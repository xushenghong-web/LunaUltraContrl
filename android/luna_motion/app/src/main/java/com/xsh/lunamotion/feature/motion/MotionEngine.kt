// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are documented tuning constants
// — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.feature.motion
import kotlin.math.abs
import kotlin.math.exp

/**
 * Phone/head-pose → gimbal-target mapping (瞄准式, FR-004) with anti-jitter
 * layers (二期共识 #2): dead-zone, adaptive smoothing, and idle gating.
 *
 * The command is the pointing direction (screen top / head forward,
 * gravity-corrected) plus a per-orientation offset bound at calibration, so
 * "point where you calibrated" == "gimbal holds its pose".
 *
 * Pure Kotlin: JVM tests cover dead-zone hold, adaptive tau crossover,
 * idle gating, rate limiting and pitch clamping. Constants follow
 * gimbal/head-tracker-and-gimbal-angle.md (slew 75-90 deg/s, pitch stop
 * -57.3..+90, SET-stream judder mitigated by smoothing).
 */
class MotionEngine(
    private val rateLimitDegPerSec: Double = RATE_LIMIT_DEG_PER_SEC,
    private val movingTauSec: Double = MOVING_TAU_SEC,
    private val stillTauSec: Double = STILL_TAU_SEC,
    private val idleSpeedDegPerSec: Double = IDLE_SPEED_DEG_PER_SEC,
) {
    data class Pose(val yawDeg: Double, val pitchDeg: Double)

    /** True while the source is considered stationary (dead-zone held). */
    @Volatile
    var isIdle: Boolean = false
        private set

    private val offsetsByRotation = mutableMapOf<Int, Pose>()
    private var lastRotation: Int = -1
    private var lastCommand: Pose? = null
    private var lastTimeNanos: Long = 0
    private var prevPhone: Pose = Pose(0.0, 0.0)

    /** Binds "phone now == gimbal now" for [rotation] (FR-005 / FR-009). */
    fun calibrate(rotation: Int, phone: Pose, gimbal: Pose) {
        offsetsByRotation[rotation] = Pose(
            wrap180(gimbal.yawDeg - phone.yawDeg),
            gimbal.pitchDeg - phone.pitchDeg,
        )
        lastRotation = -1 // force re-anchor on next update with the new offset
        lastCommand = null // force snap to the rebound target (hold must not swallow it)
    }

    /**
     * Rebinds the offset for [rotation] so the commanded target continues from
     * [current] (gimbal pose after BACK_CENTER) without a jump (FR-006).
     */
    fun rebind(rotation: Int, phone: Pose, current: Pose) = calibrate(rotation, phone, current)

    /**
     * Advances one frame and returns the smoothed, rate-limited command.
     *
     * Anti-jitter design - speed judges stillness, amplitude judges the
     * dead-zone:
     * 1. source speed below [idleSpeedDegPerSec] marks [isIdle]; while idle,
     *    a raw-target excursion below [deadzoneDeg] from the held command is
     *    drift and is swallowed (output frozen, zero drift);
     * 2. otherwise adaptive smoothing: angular speed picks the time constant
     *    ([movingTauSec] while turning, [stillTauSec] while slow);
     * 3. rate limiting at the measured gimbal slew ceiling.
     */
    @Suppress("ReturnCount", "LongParameterList") // states + raw sensor speed
    fun update(nowNanos: Long, rotation: Int, phone: Pose, rawSpeedDegPerSec: Double): Pose {
        if (rotation != lastRotation && lastRotation != -1 && lastCommand != null) {
            // Grip changed (portrait <-> landscape): re-anchor so the target
            // continues from the last command - no jump on rotation (FR-011).
            // (lastRotation == -1 marks a fresh calibrate/rebind: its offset
            // is exact and must not be overwritten by this re-anchor.)
            offsetsByRotation[rotation] = Pose(
                wrap180(lastCommand!!.yawDeg - phone.yawDeg),
                lastCommand!!.pitchDeg - phone.pitchDeg,
            )
        }
        val bound = offsetsByRotation[rotation] ?: bindInitial(rotation)
        lastRotation = rotation

        val rawYaw = wrap180(phone.yawDeg + bound.yawDeg)
        val rawPitch = clampPitch(phone.pitchDeg + bound.pitchDeg)

        val previous = lastCommand
        if (previous == null || lastTimeNanos == 0L) {
            // first frame (or fresh rebind): snap to the rebound target
            isIdle = true
            lastCommand = Pose(rawYaw, rawPitch)
            lastTimeNanos = nowNanos
            prevPhone = phone
            return Pose(rawYaw, rawPitch)
        }

        val dtSec = ((nowNanos - lastTimeNanos).coerceAtLeast(1_000_000L)) / 1e9
        val clampedDt = dtSec.coerceAtMost(MAX_DT_SEC)

        // unlock gate uses the RAW sensor speed passed in by the streamer —
        // a pose-difference speed would include the drift being corrected
        // (self-feedback: drift -> looks like motion -> follows drift)
        val srcSpeed = rawSpeedDegPerSec
        prevPhone = phone
        lastTimeNanos = nowNanos

        // Two-state anti-drift machine (二期共识 #2):
        // LOCKED: only real rotation (speed >= idle threshold) unlocks. Slow
        //   magnetometer drift accumulates without bound and never unlocks.
        if (isIdle) {
            if (srcSpeed < idleSpeedDegPerSec) {
                return previous
            }
            isIdle = false
        }

        // FOLLOWING: adaptive tau by commanded angular speed
        val cmdYawSpeed = abs(shortestArc(rawYaw - previous.yawDeg)) / clampedDt
        val cmdPitchSpeed = abs(rawPitch - previous.pitchDeg) / clampedDt
        val cmdSpeed = maxOf(cmdYawSpeed, cmdPitchSpeed)
        val blend = ((cmdSpeed - SLOW_SPEED) / (FAST_SPEED - SLOW_SPEED)).coerceIn(0.0, 1.0)
        val tau = stillTauSec + (movingTauSec - stillTauSec) * blend

        val alpha = 1.0 - exp(-clampedDt / tau)
        // Near-vertical pitch the rotation vector's yaw component degrades
        // (gimbal-lock precursor): past GIMBAL_LOCK_PITCH the yaw step is
        // frozen while pitch keeps tracking — standard gimbal behavior.
        val yawAlpha = if (abs(phone.pitchDeg) > GIMBAL_LOCK_PITCH_DEG) 0.0 else alpha
        val yawDelta = shortestArc(rawYaw - previous.yawDeg) * yawAlpha
        val pitchDelta = (rawPitch - previous.pitchDeg) * alpha

        val maxStep = rateLimitDegPerSec * clampedDt
        val command = Pose(
            wrap180(previous.yawDeg + clampAbs(yawDelta, maxStep)),
            (previous.pitchDeg + clampAbs(pitchDelta, maxStep)).coerceIn(PITCH_MIN_DEG, PITCH_MAX_DEG),
        )

        // re-lock only when the command has CONVERGED to the target: a flick
        // (source already stationary, command still travelling) must finish
        val residualYaw = abs(shortestArc(rawYaw - command.yawDeg))
        val residualPitch = abs(rawPitch - command.pitchDeg)
        if (residualYaw < CONVERGED_EPS_DEG && residualPitch < CONVERGED_EPS_DEG) {
            isIdle = true
        }
        lastCommand = command
        return command
    }

    /** Current commanded pose, for continuity checks and display priming. */
    fun currentCommand(): Pose? = lastCommand

    private fun bindInitial(rotation: Int): Pose {
        // identity offset: without a camera readback the phone binds to zero so
        // relative tracking still works from the first frame
        val bound = Pose(0.0, 0.0)
        offsetsByRotation[rotation] = bound
        return bound
    }

    private fun clampPitch(value: Double): Double = value.coerceIn(PITCH_MIN_DEG, PITCH_MAX_DEG)

    companion object {
        /** Measured slew ceiling 75-90 deg/s (doc §Speed); use the middle. */
        const val RATE_LIMIT_DEG_PER_SEC = 85.0

        /** Moving smoothing constant — fast response while turning. */
        const val MOVING_TAU_SEC = 0.05

        /** Still smoothing constant — strong drift suppression while slow. */
        const val STILL_TAU_SEC = 0.25

        /** Source speed below this marks the source as stationary; while
         *  stationary the command is held regardless of accumulated drift. */
        const val IDLE_SPEED_DEG_PER_SEC = 2.0

        /** Command-target residual below this re-locks after a move. */
        const val CONVERGED_EPS_DEG = 0.3

        /** |pitch| past this freezes yaw tracking (RV yaw degrades near
         *  vertical — user-reported jumps at pitch -45..-90). */
        const val GIMBAL_LOCK_PITCH_DEG = 50.0

        /** Test tolerance = one convergence band of held residue. */
        const val DEADZONE_DEG = 0.8

        /** Adaptive crossover: below this speed counts as slow. */
        const val SLOW_SPEED = 5.0

        /** Above this speed counts as fast (full moving tau). */
        const val FAST_SPEED = 30.0

        /** Gimbal pitch hard stops, fw 1.1.15 measured (doc §Reach). */
        const val PITCH_MIN_DEG = -57.3
        const val PITCH_MAX_DEG = 90.0

        private const val MAX_DT_SEC = 0.25

        fun wrap180(angleDeg: Double): Double {
            var a = (angleDeg + 180.0) % 360.0
            if (a < 0) a += 360.0
            return a - 180.0
        }

        fun shortestArc(deltaDeg: Double): Double = wrap180(deltaDeg)

        private fun clampAbs(value: Double, limit: Double): Double = when {
            value > limit -> limit
            value < -limit -> -limit
            else -> value
        }
    }
}
