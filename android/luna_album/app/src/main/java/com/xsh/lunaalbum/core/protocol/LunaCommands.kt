// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.protocol

/**
 * Luna command dictionary subset + protobuf body builders/parsers for the
 * album app (session entry only; media commands join in Stage 2).
 *
 * Command codes from enums/luna_message_codes.json; body encodings follow the
 * hardware-verified references (host/luna_ctrl/camera.py, host/luna_ble_test/,
 * gimbal/head-tracker-and-gimbal-angle.md — fw 1.1.15/1.1.22 live-tested;
 * luna_motion carries the same spine with cmd 118 {1:5} for its live view).
 */
object Luna {
    const val CMD_GET_OPTIONS = 8
    const val CMD_GET_FILE_EXTRA = 11 // extra_type=1 metadata, 2=NV12 thumbnail (fw 1.2.7 calibrated)
    const val CMD_GET_FILEINFO_LIST = 38 // empty body → full list (fw 1.2.7 field-calibrated)
    const val CMD_CHECK_AUTHORIZATION = 39
    const val CMD_REQUEST_AUTHORIZATION = 86
    const val CMD_SET_ACCESS_CAMERA_FILE_STATE = 118
    const val CMD_ENCRYPT_CAPABILITY_QUERY = 240
    const val CMD_ENCRYPT_KEY_EXCHANGE = 241

    const val REPLY_OK = 200
    const val REPLY_REJECTED = 500

    // cmd 86 approval push notifications (BLE provisioning consumes these)
    const val NOTIFY_AUTHORIZATION_RESULT = 8209
    const val NOTIFY_CHECK_AUTHORIZATION_RESULT = 8228

    // GetOptions option-type numbers (device info + wifi credentials)
    const val OPT_SERIAL = 15
    const val OPT_WIFI_INFORMATION = 36
    const val OPT_FIRMWARE = 30
    const val OPT_MODEL = 48

    // cmd 118 SET_ACCESS_CAMERA_FILE_STATE values; the album app lives in the
    // media-library state {1:1} (protocol/media.md: the official app sends it
    // before opening a clip; {1:5} is luna_motion's shooting view instead).
    const val FILE_STATE_MEDIA = 1

    // cmd 11 GET_FILE_EXTRA types (protocol/media.md, fw 1.2.7 field-calibrated)
    const val EXTRA_TYPE_METADATA = 1
    const val EXTRA_TYPE_THUMBNAIL = 2

    fun getOptionsBody(types: List<Int>): ByteArray = Proto.optionsBody(types)

    /** cmd 11 body: field 1 = camera URI, field 2 = extra type (2 = NV12 thumbnail). */
    fun getFileExtraBody(uri: String, extraType: Int): ByteArray =
        Proto.blob(1, uri.encodeToByteArray()) + Proto.integer(2, extraType)

    /** cmd 39 body: blob(1, uuid) + integer(2, 1) + blob(3, uuid). */
    fun checkAuthBody(identity: String): ByteArray {
        val id = identity.encodeToByteArray()
        return Proto.blob(1, id) + Proto.integer(2, 1) + Proto.blob(3, id)
    }

    fun requestAuthorizationBody(): ByteArray = Proto.integer(1, 1)

    /** cmd 241 body: scheme 3 (P-256 ECDH) + 65-byte uncompressed public point. */
    fun keyExchangeBody(publicPoint: ByteArray): ByteArray =
        Proto.integer(1, SCHEME_P256_AESGCM) + Proto.blob(2, publicPoint)

    /** cmd 118 body for the media-library state (album session entry). */
    fun mediaLibraryBody(): ByteArray = Proto.integer(1, FILE_STATE_MEDIA)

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

    const val SCHEME_P256_AESGCM = 3
}

data class DeviceInfo(val model: String, val serial: String, val firmware: String)

data class WifiCredentials(val ssid: String, val password: String)

data class KeyExchangeReply(val errorCode: Long, val peerPoint: ByteArray?)
