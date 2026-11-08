// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProtoTest {

    @Test
    fun `FR-001 varint 编码与参考实现一致`() {
        assertArrayEquals(byteArrayOf(0x00), Proto.varint(0))
        assertArrayEquals(byteArrayOf(0x01), Proto.varint(1))
        assertArrayEquals(byteArrayOf(0x7f), Proto.varint(127))
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x01), Proto.varint(128))
        assertArrayEquals(byteArrayOf(0xff.toByte(), 0x01), Proto.varint(255))
        assertArrayEquals(byteArrayOf(0x96.toByte(), 0x01), Proto.varint(150))
    }

    @Test
    fun `FR-004 fixed32 浮点小端编码一致`() {
        val bytes = Proto.fixed32(2, 10.0f)
        assertArrayEquals(
            byteArrayOf(0x15, 0x00, 0x00, 0x20, 0x41),
            bytes,
        )
    }

    @Test
    fun `FR-004 嵌套消息与字段解析往返`() {
        val angle = Proto.fixed32(2, 30.0f) + Proto.fixed32(3, -125.5f)
        val body = Proto.integer(1, 5) + Proto.blob(5, angle)
        assertEquals(5L, Proto.oneLong(body, 1))
        val parsed = Proto.oneBytes(body, 5)!!
        assertEquals(30.0f, Proto.oneFloat(parsed, 2)!!)
        assertEquals(-125.5f, Proto.oneFloat(parsed, 3)!!)
        assertNull(Proto.oneFloat(parsed, 1))
    }

    @Test
    fun `FR-004 重复字段取最后一次出现`() {
        val body = Proto.integer(1, 7) + Proto.integer(1, 9)
        assertEquals(9L, Proto.oneLong(body, 1))
    }

    @Test
    fun `FR-005 缺省字段返回默认值`() {
        val body = Proto.integer(2, 1)
        assertEquals(0L, Proto.oneLong(body, 1))
    }

    @Test
    fun `FR-001 加密能力回包 varint 与 packed 两种都解析`() {
        val varintForm = Proto.integer(1, 1) + Proto.integer(1, 3) + Proto.integer(1, 7)
        assertEquals(listOf(1, 3, 7), Proto.encryptionSchemes(varintForm))
        val packed = Proto.blob(1, byteArrayOf(1, 3, 7))
        assertEquals(listOf(1, 3, 7), Proto.encryptionSchemes(packed))
    }

    @Test
    fun `FR-001 GetOptions 请求体按序编码`() {
        assertArrayEquals(
            byteArrayOf(0x08, 0x30, 0x08, 0x0f, 0x08, 0x1e),
            Proto.optionsBody(listOf(48, 15, 30)),
        )
    }

    @Test(expected = MalformedProtoException::class)
    fun `FR-004 截断的长度字段抛 MalformedProtoException`() {
        Proto.fields(byteArrayOf(0x0a, 0x05, 0x01))
    }
}
