// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Golden vectors generated from host/luna_ble_test/ucd2.py (reference impl). */
class Ucd2FrameTest {

    @Test
    fun `FR-003 校验和空串为初始值`() {
        assertEquals(0xFFFFFFFF.toInt(), Ucd2.checksum(ByteArray(0)))
    }

    @Test
    fun `FR-003 校验和单零字节匹配参考实现`() {
        assertEquals(0xC704DD7B.toInt(), Ucd2.checksum(byteArrayOf(0)))
    }

    @Test
    fun `FR-003 校验和帧头匹配参考实现`() {
        assertEquals(0xFE67AA16.toInt(), Ucd2.checksum("UCD2".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `FR-003 校验和 preface 匹配参考实现`() {
        val preface = byteArrayOf(
            0x11, 0x00, 0x00, 0x00, 0x06, 0x00, 0x00, 0xaf.toByte(), 0xfa.toByte(),
            0xaf.toByte(), 0xfa.toByte(), 0xaf.toByte(), 0xfa.toByte(), 0xaf.toByte(),
            0xfa.toByte(), 0xaf.toByte(), 0xfa.toByte(),
        )
        assertEquals(0x1F56E408.toInt(), Ucd2.checksum(preface))
    }

    @Test
    fun `FR-003 校验和全值域字节匹配参考实现`() {
        val all = ByteArray(256) { it.toByte() }
        assertEquals(0x96670628.toInt(), Ucd2.checksum(all))
    }

    @Test
    fun `FR-003 明文帧编码与参考实现逐字节一致`() {
        // python: encode_frame(7, pack_request(39, 1, blob(1,uuid)+integer(2,1)+blob(3,uuid)))
        val golden = hexToBytes(
            "55434432010c04072b0000002700020100008000000a0e555549442d5445535" +
                "42d3030303110011a0e555549442d544553542d30303031c824466b",
        )
        val body = Proto.blob(1, "UUID-TEST-0001".toByteArray()) +
            Proto.integer(2, 1) + Proto.blob(3, "UUID-TEST-0001".toByteArray())
        val frame = Ucd2.encodePlainFrame(7, 39, 1, body)
        assertArrayEquals(golden, frame)
    }

    @Test
    fun `FR-003 心跳帧可被重组器识别为 type-5`() {
        val reassembler = Reassembler()
        val frames = reassembler.feed(Ucd2.heartbeatPacket(3))
        assertEquals(1, frames.size)
        assertEquals(Ucd2.TYPE_HEARTBEAT, frames[0].frameType)
        assertEquals(3, frames[0].sequence)
        assertEquals(null, frames[0].plainMessage())
    }

    @Test
    fun `FR-003 帧任意分片后重组结果一致`() {
        val body = Proto.blob(1, "x".toByteArray())
        val packet = Ucd2.encodePlainFrame(9, 8, 5, body)
        val whole = Reassembler().feed(packet)
        assertEquals(1, whole.size)
        val message = whole[0].plainMessage()!!
        assertEquals(8, message.code)
        assertEquals(5, message.identifier)
        assertArrayEquals(body, message.body)

        // feed one byte at a time — worst case chunking
        val byteWise = Reassembler()
        val collected = mutableListOf<Frame>()
        packet.forEach { byte -> collected += byteWise.feed(byteArrayOf(byte)) }
        assertEquals(1, collected.size)
        assertArrayEquals(packet, collected[0].raw)
    }

    @Test
    fun `FR-003 粘包与半帧混合重组`() {
        val a = Ucd2.encodePlainFrame(1, 3, 1, ByteArray(0))
        val b = Ucd2.encodePlainFrame(2, 4, 2, ByteArray(2))
        val reassembler = Reassembler()
        assertTrue(reassembler.feed(a.copyOfRange(0, 10)).isEmpty())
        val frames = reassembler.feed(a.copyOfRange(10, a.size) + b)
        assertEquals(2, frames.size)
        assertEquals(3, frames[0].plainMessage()?.code)
        assertEquals(4, frames[1].plainMessage()?.code)
    }

    @Test
    fun `FR-003 坏校验和帧被丢弃并向前重同步`() {
        val good = Ucd2.encodePlainFrame(1, 3, 1, ByteArray(0))
        val bad = good.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        val reassembler = Reassembler()
        val frames = reassembler.feed(bad + good)
        assertEquals(1, frames.size)
        assertEquals(1, reassembler.badChecksums)
    }

    @Test
    fun `FR-003 前导垃圾字节被跳过`() {
        val good = Ucd2.encodePlainFrame(1, 3, 1, ByteArray(0))
        val reassembler = Reassembler()
        val frames = reassembler.feed(byteArrayOf(1, 2, 3) + good)
        assertEquals(1, frames.size)
        assertEquals(3, frames[0].plainMessage()?.code)
    }

    @Test
    fun `FR-003 方案三封包往返一致`() {
        val sealer = FrameSealer { plaintext, _ ->
            // deterministic fake, same length contract as real AES-GCM:
            // nonce(12) + tag(16) + ciphertext(plaintext reversed, equal length)
            ByteArray(12) { 1 } + ByteArray(16) { 2 } + plaintext.reversedArray()
        }
        val packet = Ucd2.encodeEncryptedFrame(5, 241, 9, byteArrayOf(8, 1), sealer)
        val frames = Reassembler().feed(packet)
        assertEquals(1, frames.size)
        assertTrue(frames[0].scheme3Encrypted)
        val unsealer = FrameUnsealer { nonce, ciphertextAndTag, _ ->
            require(nonce[0] == 1.toByte())
            val ciphertext = ciphertextAndTag.copyOfRange(0, ciphertextAndTag.size - 16)
            ciphertext.reversedArray()
        }
        val message = frames[0].decryptMessage(unsealer)
        requireNotNull(message)
        assertEquals(241, message.code)
        assertArrayEquals(byteArrayOf(8, 1), message.body)
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) or Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
