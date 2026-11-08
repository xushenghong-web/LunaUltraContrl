// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class Scheme3Test {

    @Test
    fun `FR-001 密钥对公钥为 65 字节未压缩点`() {
        val (_, point) = Scheme3.generateKeyPair()
        assertEquals(65, point.size)
        assertEquals(4.toByte(), point[0])
    }

    @Test
    fun `FR-001 ECDH 自交换双方派生密钥一致`() {
        val (privateA, publicA) = Scheme3.generateKeyPair()
        val (privateB, publicB) = Scheme3.generateKeyPair()
        val keyA = Scheme3.deriveSessionKey(privateA, publicB)
        val keyB = Scheme3.deriveSessionKey(privateB, publicA)
        assertEquals(16, keyA.size)
        assertArrayEquals(keyA, keyB)
    }

    @Test
    fun `FR-001 AES-GCM 封印往返`() {
        val (privateA, publicA) = Scheme3.generateKeyPair()
        val key = Scheme3.deriveSessionKey(privateA, publicA)
        val nonce = ByteArray(12) { 7 }
        val aad = "header".toByteArray()
        val plaintext = "luna-payload".toByteArray()
        val sealed = Scheme3.seal(key, nonce, plaintext, aad)
        assertEquals(plaintext.size + 16, sealed.size)
        val opened = Scheme3.open(key, nonce, sealed, aad)
        assertArrayEquals(plaintext, opened)
    }

    @Test
    fun `FR-001 AAD 篡改导致解密失败`() {
        val (privateKey, publicPoint) = Scheme3.generateKeyPair()
        val key = Scheme3.deriveSessionKey(privateKey, publicPoint)
        val sealed = Scheme3.seal(key, ByteArray(12), byteArrayOf(1, 2, 3), ByteArray(12))
        org.junit.Assert.assertThrows(Exception::class.java) {
            Scheme3.open(key, ByteArray(12), sealed, byteArrayOf(0, 0))
        }
    }

    @Test
    fun `FR-001 非法公钥长度被拒绝`() {
        val (privateKey, _) = Scheme3.generateKeyPair()
        val bad = ByteArray(64) { 4 }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            Scheme3.deriveSessionKey(privateKey, bad)
        }
    }
}
