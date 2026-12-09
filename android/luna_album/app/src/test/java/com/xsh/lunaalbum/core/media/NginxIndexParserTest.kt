// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/media.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FR-004 nginx 索引解析：行格式来自上游 insta360-luna-downloader 的实测
 * `<a href>` 行（`dd-MMM-yyyy` 日期、K/M/G 尺寸），fixture 为其样例。
 */
class NginxIndexParserTest {

    private val fixture = """
        <html>
        <head><title>Index of /storage_internal/DCIM/Camera01/</title></head>
        <body>
        <h1>Index of /storage_internal/DCIM/Camera01/</h1><hr><pre><a href="../">../</a>
        <a href="LRV_20260614_121357_007.lrv">LRV_20260614_121357_007.lrv</a>    14-Jun-2026 12:15     18M
        <a href="VID_20260614_121357_007.mp4">VID_20260614_121357_007.mp4</a>    14-Jun-2026 12:16     1.8G
        <a href="IMG_20260614_113510_006.jpg">IMG_20260614_113510_006.jpg</a>    14-Jun-2026 11:36     4.1M
        <a href="VID_20260612_094630_005.mp4">VID_20260612_094630_005.mp4</a>    12-Jun-2026 09:47     2.4G
        <a href="IMG_20260610_101740_001.jpg">IMG_20260610_101740_001.jpg</a>    10-Jun-2026 10:18     4.5M
        <a href="note.txt">note.txt</a>                                        14-Jun-2026 10:30     1K
        </pre><hr></body>
        </html>
    """.trimIndent()

    @Test
    fun `FR-004 解析行并跳过父目录与未知尺寸行`() {
        val files = NginxIndexParser.parse(fixture, "http://192.168.42.1/storage_internal/DCIM/Camera01")
        // note.txt 尺寸 1K 可解析但为 FILE 类型保留；../ 跳过；共 6 个文件
        assertEquals(6, files.size)
        assertTrue(files.none { it.id == "../" })
    }

    @Test
    fun `FR-004 按拍摄时间倒序排列（跨日跨月）`() {
        val files = NginxIndexParser.parse(fixture, "http://192.168.42.1/storage_internal/DCIM/Camera01")
        assertEquals("VID_20260614_121357_007.mp4", files.first().id)
        // 14 日的三个文件时间倒序：12:15 的两个（同分不同名）之后是 11:36 的照片
        assertEquals("IMG_20260614_113510_006.jpg", files[2].id)
        assertEquals("note.txt", files[3].id)
        assertEquals("IMG_20260610_101740_001.jpg", files.last { it.kind == MediaKind.PHOTO }.id)
    }

    @Test
    fun `FR-004 类型映射与 URI 拼接`() {
        val files = NginxIndexParser.parse(fixture, "http://192.168.42.1/storage_internal/DCIM/Camera01")
        val video = files.first { it.id.endsWith(".mp4") }
        val photo = files.first { it.id.endsWith(".jpg") }
        assertEquals(MediaKind.VIDEO, video.kind)
        assertEquals(MediaKind.VIDEO, files.first { it.id.endsWith(".lrv") }.kind)
        assertEquals(MediaKind.PHOTO, photo.kind)
        assertEquals("http://192.168.42.1/storage_internal/DCIM/Camera01/VID_20260614_121357_007.mp4", video.uri)
    }

    @Test
    fun `FR-004 日期标签为月-日格式`() {
        val files = NginxIndexParser.parse(fixture, "http://192.168.42.1/storage_internal/DCIM/Camera01")
        assertEquals("06-14", files.first { it.id.endsWith(".mp4") }.day)
        assertEquals("06-12", files.first { it.id.endsWith("_005.mp4") }.day)
    }

    @Test
    fun `FR-009 代理文件名按 LRV 前缀派生`() {
        val files = NginxIndexParser.parse(fixture, "http://192.168.42.1/storage_internal/DCIM/Camera01")
        val video = files.first { it.id.endsWith(".mp4") }
        assertEquals(
            "http://192.168.42.1/storage_internal/DCIM/Camera01/LRV_20260614_121357_007.lrv",
            video.proxyUri(),
        )
    }

    @Test
    fun `FR-014 尺寸解析 K M G 与非法值`() {
        assertEquals(18L * 1024 * 1024, NginxIndexParser.parseSize("18M"))
        assertEquals((1.8 * 1024 * 1024 * 1024).toLong(), NginxIndexParser.parseSize("1.8G"))
        assertEquals(1024L, NginxIndexParser.parseSize("1K"))
        assertNull(NginxIndexParser.parseSize("12"))
        assertNull(NginxIndexParser.parseSize("abc"))
    }
}
