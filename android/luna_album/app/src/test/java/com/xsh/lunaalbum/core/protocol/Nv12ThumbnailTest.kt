// Kotlin guideline compliant (android-kotlin-standard)
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * FR-006 cmd 11 40-byte header + NV12 BT.709 thumbnail decoder unit tests.
 */
class Nv12ThumbnailTest {

    @Test
    fun `FR-006 合成 BT709 NV12 帧可正确解析宽高并还原白与绿像素`() {
        val w = 16
        val h = 12
        // BT.709 limited-range white: Y=235, U=128, V=128
        val whiteFrame = buildSyntheticNv12(w, h, yVal = 235, uVal = 128, vVal = 128)
        val decodedWhite = Nv12Thumbnail.decode(whiteFrame, maxEdge = 0)
        assertNotNull(decodedWhite)
        assertEquals(w, decodedWhite!!.width)
        assertEquals(h, decodedWhite.height)
        val px = decodedWhite.argb[0]
        assertTrue(abs(((px shr 16) and 0xFF) - 255) <= 2)
        assertTrue(abs(((px shr 8) and 0xFF) - 255) <= 2)
        assertTrue(abs((px and 0xFF) - 255) <= 2)

        // BT.709 limited-range pure green: Y=173, U=42, V=26
        val greenFrame = buildSyntheticNv12(w, h, yVal = 173, uVal = 42, vVal = 26)
        val decodedGreen = Nv12Thumbnail.decode(greenFrame, maxEdge = 0)!!
        val gpx = decodedGreen.argb[0]
        assertTrue(((gpx shr 16) and 0xFF) < 10)
        assertTrue(((gpx shr 8) and 0xFF) > 240)
        assertTrue((gpx and 0xFF) < 10)
    }

    @Test
    fun `FR-006 下采样步长按长边限制输出小图尺寸`() {
        val frame = buildSyntheticNv12(1280, 720, yVal = 128, uVal = 128, vVal = 128)
        val thumb = Nv12Thumbnail.decode(frame, maxEdge = 420)
        assertNotNull(thumb)
        assertTrue("downsampled width should be <= 420, got ${thumb!!.width}", thumb.width <= 420)
        assertTrue("downsampled height should be <= 240, got ${thumb.height}", thumb.height <= 240)
    }

    @Test
    fun `FR-006 截断或非法头安全返回 null`() {
        assertNull(Nv12Thumbnail.decode(ByteArray(10)))
        val truncated = buildSyntheticNv12(16, 12, 128, 128, 128).copyOf(100)
        assertNull(Nv12Thumbnail.decode(truncated))
    }

    private fun buildSyntheticNv12(w: Int, h: Int, yVal: Int, uVal: Int, vVal: Int): ByteArray {
        val total = Nv12Thumbnail.HEADER_BYTES + w * h + (w * h) / 2
        val buf = ByteArray(total)
        writeLeInt(buf, 0, 1)
        writeLeInt(buf, 4, total)
        writeLeInt(buf, 16, w)
        writeLeInt(buf, 20, h)
        val yStart = Nv12Thumbnail.HEADER_BYTES
        for (i in 0 until w * h) buf[yStart + i] = yVal.toByte()
        val uvStart = yStart + w * h
        var idx = uvStart
        while (idx < total) {
            buf[idx] = uVal.toByte()
            buf[idx + 1] = vVal.toByte()
            idx += 2
        }
        return buf
    }

    private fun writeLeInt(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
