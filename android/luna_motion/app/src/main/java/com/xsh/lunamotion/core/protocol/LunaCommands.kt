// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.core.protocol

/**
 * Luna command dictionary subset + protobuf body builders/parsers.
 *
 * Command codes from enums/luna_message_codes.json; body encodings follow the
 * hardware-verified references (host/luna_ctrl/camera.py, host/luna_ble_test/,
 * gimbal/head-tracker-and-gimbal-angle.md — fw 1.1.15/1.1.22 live-tested).
 */
object Luna {
    const val CMD_PHOTO = 3
    const val CMD_RECORD_START = 4
    const val CMD_RECORD_STOP = 5
    const val CMD_GET_STATUS = 15
    const val CMD_GET_OPTIONS = 8
    const val CMD_CHECK_AUTHORIZATION = 39
    const val CMD_REQUEST_AUTHORIZATION = 86
    const val CMD_SET_ACCESS_CAMERA_FILE_STATE = 118
    const val CMD_GIMBAL_CONTROL = 226
    const val CMD_ENCRYPT_CAPABILITY_QUERY = 240
    const val CMD_ENCRYPT_KEY_EXCHANGE = 241

    const val REPLY_OK = 200
    const val REPLY_REJECTED = 500

    const val NOTIFY_CAPTURE_STATUS = 8208
    const val NOTIFY_AUTHORIZATION_RESULT = 8209
    const val NOTIFY_CHECK_AUTHORIZATION_RESULT = 8228

    // GetOptions option-type numbers (device info + wifi credentials)
    const val OPT_SERIAL = 15
    const val OPT_WIFI_INFORMATION = 36
    const val OPT_FIRMWARE = 30
    const val OPT_MODEL = 48

    // GimbalControl actions (cmd 226)
    const val GIMBAL_ACTION_BACK_CENTER = 2
    const val GIMBAL_ACTION_SET_ANGLE = 5
    const val GIMBAL_ACTION_GET_ANGLE = 6

    // cmd 118 SET_ACCESS_CAMERA_FILE_STATE values; {1:5} wakes the gimbal
    const val FILE_STATE_SHOOTING_VIEW = 5

    // cmd 15/8208 capture states: 0 and 8 are idle, anything else records
    internal const val CAPTURE_STATE_IDLE_0 = 0L
    internal const val CAPTURE_STATE_IDLE_8 = 8L

    fun getOptionsBody(types: List<Int>): ByteArray = Proto.optionsBody(types)

    /** cmd 39 body: blob(1, uuid) + integer(2, 1) + blob(3, uuid). */
    fun checkAuthBody(identity: String): ByteArray {
        val id = identity.encodeToByteArray()
        return Proto.blob(1, id) + Proto.integer(2, 1) + Proto.blob(3, id)
    }

    fun requestAuthorizationBody(): ByteArray = Proto.integer(1, 1)

    /** cmd 241 body: scheme 3 (P-256 ECDH) + 65-byte uncompressed public point. */
    fun keyExchangeBody(publicPoint: ByteArray): ByteArray =
        Proto.integer(1, SCHEME_P256_AESGCM) + Proto.blob(2, publicPoint)

    fun wakeGimbalBody(): ByteArray = Proto.integer(1, FILE_STATE_SHOOTING_VIEW)

    fun gimbalRecenterBody(): ByteArray = Proto.integer(1, GIMBAL_ACTION_BACK_CENTER)

    fun gimbalGetAngleBody(): ByteArray = Proto.integer(1, GIMBAL_ACTION_GET_ANGLE)

    /**
     * cmd 226 action 5: `GimbalControl {action=1; angle=5 {pitch=2; yaw=3}}`.
     * Roll omitted (Luna is Roll Lock / firmware-fixed; verified readback 0).
     */
    fun gimbalSetAngleBody(pitch: Float, yaw: Float): ByteArray =
        Proto.integer(1, GIMBAL_ACTION_SET_ANGLE) +
            Proto.blob(5, Proto.fixed32(2, pitch) + Proto.fixed32(3, yaw))

    fun recordStartBody(): ByteArray = byteArrayOf(0x08, 0x01) // {1: 1}
    fun recordStopBody(): ByteArray = byteArrayOf(0x10, 0x01) // {2: 1}

    /** cmd 8 reply field 2 nests the requested options. */
    @Suppress("ReturnCount") // parse chain mirrors the Python reference one-to-one
    fun parseDeviceReply(body: ByteArray): DeviceInfo? {
        val info = Proto.oneBytes(body, 2) ?: return null
        val model = Proto.oneBytes(info, OPT_MODEL)?.toString(Charsets.UTF_8)
        val serial = Proto.oneBytes(info, OPT_SERIAL)?.toString(Charsets.UTF_8)
        val firmware = Proto.oneBytes(info, OPT_FIRMWARE)?.toString(Charsets.UTF_8)
        return DeviceInfo(model.orEmpty(), serial.orEmpty(), firmware.orEmpty())
    }

    /** cmd 8 [36] reply: field 2 → field 36 → {1: ssid, 2: password}. */
    fun parseWifiReply(body: ByteArray): WifiCredentials? =
        Proto.oneBytes(body, 2)
            ?.let { Proto.oneBytes(it, OPT_WIFI_INFORMATION) }
            ?.let { information ->
                WifiCredentials(
                    Proto.oneBytes(information, 1)?.toString(Charsets.UTF_8).orEmpty(),
                    Proto.oneBytes(information, 2)?.toString(Charsets.UTF_8).orEmpty(),
                )
            }
            ?.takeIf { it.ssid.isNotEmpty() && it.password.isNotEmpty() }

    /** cmd 241 reply: field 1 = error code (success is 1!), field 2 = P-256 point. */
    fun parseKeyExchangeReply(body: ByteArray): KeyExchangeReply {
        val errorCode = Proto.oneLong(body, 1)
        val peer = Proto.oneBytes(body, 2)
        return KeyExchangeReply(errorCode, peer)
    }

    /** cmd 39 reply: field 1 = status (0 authorized, 1 new identity). */
    fun parseAuthorizationStatus(body: ByteArray): Long = Proto.oneLong(body, 1)

    /**
     * cmd 86 result push (8209/8228): field 1 = result (0 approved),
     * field 2 = operation (0/1 are approval decisions).
     */
    fun parseApprovalDecision(body: ByteArray): Pair<Long, Long>? {
        val result = Proto.oneLong(body, 1)
        val operation = Proto.oneLong(body, 2)
        return if (operation == 0L || operation == 1L) result to operation else null
    }

    /** cmd 15 reply / 8208 notification: field 1 = nested {1: state, 2: seconds}. */
    fun parseCaptureStatus(body: ByteArray): CaptureStatus? {
        val nested = Proto.oneBytes(body, 1) ?: return null
        val state = Proto.oneLong(nested, 1)
        val seconds = Proto.oneLong(nested, 2)
        return CaptureStatus(state, seconds)
    }

    /** cmd 226 action 6 reply: `GimbalControlResp {grf=1; roll=2; pitch=3; yaw=4}`. */
    fun parseGimbalAngleReply(body: ByteArray): GimbalAngle? {
        val grf = Proto.oneLong(body, 1)
        val roll = Proto.oneFloat(body, 2)
        val pitch = Proto.oneFloat(body, 3)
        val yaw = Proto.oneFloat(body, 4)
        if (pitch == null || yaw == null) return null
        return GimbalAngle(grf, roll ?: 0f, pitch, yaw)
    }

    const val SCHEME_P256_AESGCM = 3

    /** Gimbal pitch hard stops measured on fw 1.1.15 (head-tracker doc §Reach). */
    const val PITCH_MIN_DEG = -57.3f
    const val PITCH_MAX_DEG = 90f
}

data class DeviceInfo(val model: String, val serial: String, val firmware: String)

data class WifiCredentials(val ssid: String, val password: String)

data class KeyExchangeReply(val errorCode: Long, val peerPoint: ByteArray?)

data class CaptureStatus(val state: Long, val seconds: Long) {
    val recording: Boolean get() = state != Luna.CAPTURE_STATE_IDLE_0 &&
        state != Luna.CAPTURE_STATE_IDLE_8
}

data class GimbalAngle(val grf: Long, val roll: Float, val pitch: Float, val yaw: Float)
