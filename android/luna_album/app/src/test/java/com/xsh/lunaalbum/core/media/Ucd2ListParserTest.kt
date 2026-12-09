// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: byte offsets and thresholds are protocol layout constants
// field-calibrated against appdev/test/calib_cmd38.bin — suppress MagicNumber
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FR-004 cmd 38 校准回归：fixture 为 2026-12-09 固件 v1.2.7 实机回包
 * （69303B、22 个文件，资源 calib_cmd38.bin）。
 */
class Ucd2ListParserTest {

    private fun fixture(): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("calib_cmd38.bin")!!.readBytes()

    @Test
    fun `FR-004 解析 22 个文件条目并倒序`() {
        val files = Ucd2ListParser.parse(fixture())
        assertEquals(22, files.size)
        // 相机按最旧在前返回；UI 需要最新在前（首条应为最后拍摄的 027）
        assertEquals("VID_20261206_163050_027.mp4", files.first().id)
        assertEquals("VID_20261206_100940_001.mp4", files.last().id)
    }

    @Test
    fun `FR-004 字段语义：路径、精确字节数、时长秒、类型`() {
        val files = Ucd2ListParser.parse(fixture())
        val first = files.first()
        assertEquals("/storage_internal/DCIM/Camera01/VID_20261206_163050_027.mp4", first.uri)
        assertEquals(356_718_638L, first.sizeBytes)
        assertEquals("0:29", first.duration) // 29 s（4K 高码率 ~98Mbps）
        assertEquals(MediaKind.VIDEO, first.kind)
        val photo = files.first { it.id.endsWith(".jpg") }
        assertEquals(7_501_249L, photo.sizeBytes)
        assertEquals("", photo.duration) // 照片无时长
        assertEquals(MediaKind.PHOTO, photo.kind)
    }

    @Test
    fun `FR-004 日期标签与标题行来自文件名时间戳`() {
        val files = Ucd2ListParser.parse(fixture())
        assertTrue(files.all { it.day == "12-06" })
        assertTrue(files.all { it.caption.startsWith("12-06 · ") })
    }

    @Test
    fun `FR-014 精确字节数可供 MediaStore 精确匹配`() {
        val files = Ucd2ListParser.parse(fixture())
        assertTrue(files.all { it.sizeBytes > 0 })
    }
}
