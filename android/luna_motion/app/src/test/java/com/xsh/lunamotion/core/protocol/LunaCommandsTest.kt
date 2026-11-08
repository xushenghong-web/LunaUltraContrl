// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.core.protocol

import com.xsh.lunamotion.core.crypto.Scheme3
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Golden bodies cross-checked against gimbal/head-tracker-and-gimbal-angle.md. */
class LunaCommandsTest {

    @Test
    fun `FR-004 SET_ANGLE 体与文档手拼字节逐位一致`() {
        // doc example: SET_ANGLE pitch 10.0 yaw 30.0 → 08 05 2a 0a 15 00 00 20 41 1d 00 00 f0 41
        val expected = byteArrayOf(
            0x08, 0x05, 0x2a, 0x0a,
            0x15, 0x00, 0x00, 0x20, 0x41, // field 2 (pitch) fixed32 = 10.0f
            0x1d, 0x00, 0x00, (0xf0).toByte(), 0x41, // field 3 (yaw) fixed32 = 30.0f
        )
        assertArrayEquals(expected, Luna.gimbalSetAngleBody(pitch = 10.0f, yaw = 30.0f))
    }

    @Test
    fun `FR-004 负角度编码往返`() {
        val body = Luna.gimbalSetAngleBody(pitch = -57.3f, yaw = -179.9f)
        val angle = Proto.oneBytes(body, 5)!!
        assertEquals(-57.3f, Proto.oneFloat(angle, 2)!!, 1e-4f)
        assertEquals(-179.9f, Proto.oneFloat(angle, 3)!!, 1e-4f)
    }

    @Test
    fun `FR-004 GET_ANGLE 与回正与唤醒体一致`() {
        assertArrayEquals(byteArrayOf(0x08, 0x06), Luna.gimbalGetAngleBody())
        assertArrayEquals(byteArrayOf(0x08, 0x02), Luna.gimbalRecenterBody())
        assertArrayEquals(byteArrayOf(0x08, 0x05), Luna.wakeGimbalBody())
    }

    @Test
    fun `FR-008 录像开始停止体与实机验证编码一致`() {
        assertArrayEquals(byteArrayOf(0x08, 0x01), Luna.recordStartBody())
        assertArrayEquals(byteArrayOf(0x10, 0x01), Luna.recordStopBody())
    }

    @Test
    fun `FR-003 授权检查体为 uuid 双写与操作码`() {
        val body = Luna.checkAuthBody("UUID-X")
        val f1 = Proto.oneBytes(body, 1)!!
        val f2 = Proto.oneLong(body, 2)
        val f3 = Proto.oneBytes(body, 3)!!
        assertArrayEquals("UUID-X".toByteArray(), f1)
        assertEquals(1L, f2)
        assertArrayEquals(f1, f3)
    }

    @Test
    fun `FR-008 录制状态解析 0 和 8 为空闲其余为录制`() {
        fun statusBody(state: Long, seconds: Long) =
            Proto.blob(1, Proto.integer(1, state) + Proto.integer(2, seconds))
        assertFalse(Luna.parseCaptureStatus(statusBody(0, 0))!!.recording)
        assertFalse(Luna.parseCaptureStatus(statusBody(8, 0))!!.recording)
        assertTrue(Luna.parseCaptureStatus(statusBody(3, 37))!!.recording)
        assertEquals(37L, Luna.parseCaptureStatus(statusBody(3, 37))!!.seconds)
        assertNull(Luna.parseCaptureStatus(ByteArray(0)))
    }

    @Test
    fun `FR-001 设备信息回包解析型号序列号固件`() {
        val info = Proto.blob(48, "Insta360 Luna Ultra".toByteArray()) +
            Proto.blob(15, "SN123".toByteArray()) +
            Proto.blob(30, "1.1.22".toByteArray())
        val body = Proto.blob(2, info)
        val parsed = Luna.parseDeviceReply(body)!!
        assertEquals("Insta360 Luna Ultra", parsed.model)
        assertEquals("SN123", parsed.serial)
        assertEquals("1.1.22", parsed.firmware)
    }

    @Test
    fun `FR-001 Wi-Fi 凭据回包解析`() {
        val information = Proto.blob(1, "Luna-Ultra-ABCD".toByteArray()) +
            Proto.blob(2, "secret-pw".toByteArray())
        val body = Proto.blob(2, Proto.blob(36, information))
        val wifi = Luna.parseWifiReply(body)!!
        assertEquals("Luna-Ultra-ABCD", wifi.ssid)
        assertEquals("secret-pw", wifi.password)
    }

    @Test
    fun `FR-001 密钥交换回包解析成功码为 1`() {
        val peer = ByteArray(65) { if (it == 0) 4 else (it and 0x7f).toByte() }
        val ok = Luna.parseKeyExchangeReply(Proto.integer(1, 1) + Proto.blob(2, peer))
        assertEquals(Scheme3.ENCRYPT_ERROR_NONE, ok.errorCode)
        assertEquals(65, ok.peerPoint!!.size)
        val failed = Luna.parseKeyExchangeReply(Proto.integer(1, 3))
        assertEquals(3L, failed.errorCode)
        assertNull(failed.peerPoint)
    }

    @Test
    fun `FR-001 授权回包与批准推送解析`() {
        assertEquals(0L, Luna.parseAuthorizationStatus(Proto.integer(1, 0)))
        assertEquals(1L, Luna.parseAuthorizationStatus(Proto.integer(1, 1)))
        val approval = Proto.integer(1, 0) + Proto.integer(2, 1)
        assertEquals(0L to 1L, Luna.parseApprovalDecision(approval))
        assertNull(Luna.parseApprovalDecision(Proto.integer(1, 0) + Proto.integer(2, 9)))
    }

    @Test
    fun `FR-004 云台角度回包解析 float 字段`() {
        val body = Proto.integer(1, 0) +
            Proto.fixed32(3, 12.5f) + Proto.fixed32(4, -88.25f)
        val angle = Luna.parseGimbalAngleReply(body)!!
        assertEquals(0L, angle.grf)
        assertEquals(12.5f, angle.pitch)
        assertEquals(-88.25f, angle.yaw)
    }
}
