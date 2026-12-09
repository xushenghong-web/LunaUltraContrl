// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.protocol

import com.xsh.lunaalbum.core.crypto.Scheme3
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Golden bodies cross-checked against gimbal/head-tracker-and-gimbal-angle.md
 *  and protocol/media.md (album: session entry + auth only). */
class LunaCommandsTest {

    @Test
    fun `FR-003 媒体库态体为 118 1 1 与 protocol-media 文档一致`() {
        // media.md: the official app sends cmd 118 {1:1} before opening a clip
        assertArrayEquals(byteArrayOf(0x08, 0x01), Luna.mediaLibraryBody())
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
}
