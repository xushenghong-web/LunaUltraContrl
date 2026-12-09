// Kotlin guideline compliant (android-kotlin-standard)
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.media

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * FR-007 HTTP Range 断点续传下载器单测（手写 FakeHttpURLConnection，零外部依赖）。
 */
class MediaDownloaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `FR-007 完整 200 下载并回报 100 进度`() = runTest {
        val payload = ByteArray(128 * 1024) { (it * 31 and 0xFF).toByte() }
        val downloader = MediaDownloader(connectionFactory = { url -> RangeFakeConnection(url, payload) })
        val part = File(tempFolder.root, "VID_001.mp4.part")
        val reported = mutableListOf<Int>()
        val result = downloader.download("http://192.168.42.1/VID_001.mp4", part, payload.size.toLong()) { done, tot ->
            reported.add(MediaDownloader.percentOf(done, tot))
        }
        assertEquals(payload.size.toLong(), result.totalBytes)
        assertEquals(0L, result.resumedFromBytes)
        assertArrayEquals(payload, part.readBytes())
        assertEquals(100, reported.last())
    }

    @Test
    fun `FR-007 已有半截 part 文件时通过 Range 206 断点续传不回退`() = runTest {
        val payload = ByteArray(200 * 1024) { (it * 17 and 0xFF).toByte() }
        val prefixLen = 73_216
        val downloader = MediaDownloader(connectionFactory = { url -> RangeFakeConnection(url, payload) })
        val part = File(tempFolder.root, "VID_002.mp4.part")
        part.writeBytes(payload.copyOfRange(0, prefixLen))
        val downloadedTrace = mutableListOf<Long>()
        val result = downloader.download("http://192.168.42.1/VID_002.mp4", part, payload.size.toLong()) { done, _ ->
            downloadedTrace.add(done)
        }
        assertEquals(prefixLen.toLong(), result.resumedFromBytes)
        assertEquals(payload.size.toLong(), result.totalBytes)
        assertTrue("progress must start from existing bytes", downloadedTrace.first() >= prefixLen.toLong())
        assertArrayEquals(payload, part.readBytes())
    }

    @Test
    fun `FR-007 暂存文件已完整时经 416 Content-Range 校验直接完成且不重传`() = runTest {
        val payload = ByteArray(16 * 1024) { (it and 0xFF).toByte() }
        var requests = 0
        val downloader = MediaDownloader(
            connectionFactory = { url ->
                requests += 1
                RangeFakeConnection(url, payload)
            },
        )
        val part = File(tempFolder.root, "IMG_001.jpg.part")
        part.writeBytes(payload)
        // cmd 38 字节数可能比 HTTP 实长略小 3KB，仍须以 HTTP Content-Range 为事实源
        val result = downloader.download(
            "http://192.168.42.1/IMG_001.jpg",
            part,
            expectedSize = payload.size.toLong() - 3_090L,
        ) { _, _ -> }
        assertEquals(1, requests)
        assertEquals(payload.size.toLong(), result.totalBytes)
        assertEquals(payload.size.toLong(), result.resumedFromBytes)
        assertArrayEquals(payload, part.readBytes())
    }

    @Test
    fun `FR-009 代理文件不存在时抛出 HttpStatusException 404 供上层回退原片`() = runTest {
        val downloader = MediaDownloader(
            connectionFactory = { url -> RangeFakeConnection(url, ByteArray(0), forcedStatus = 404) },
        )
        val part = File(tempFolder.root, "LRV_001.lrv.part")
        var caught: HttpStatusException? = null
        try {
            downloader.download("http://192.168.42.1/LRV_001.lrv", part, -1L) { _, _ -> }
        } catch (error: HttpStatusException) {
            caught = error
        }
        assertEquals(404, caught?.statusCode)
    }

    private class RangeFakeConnection(
        rawUrl: String,
        private val payload: ByteArray,
        private val forcedStatus: Int? = null,
    ) : HttpURLConnection(URL(rawUrl)) {

        private val headers = mutableMapOf<String, String>()
        private var sliceStart = 0

        override fun setRequestProperty(key: String, value: String) {
            headers[key] = value
        }

        override fun getResponseCode(): Int {
            if (forcedStatus != null) return forcedStatus
            val range = headers["Range"]
            return if (range != null && range.startsWith("bytes=")) {
                sliceStart = range.removePrefix("bytes=").substringBefore('-').toInt()
                if (sliceStart >= payload.size) 416 else 206
            } else {
                sliceStart = 0
                200
            }
        }

        override fun getHeaderField(name: String?): String? {
            if (!name.equals("Content-Range", ignoreCase = true) || headers["Range"] == null) return null
            return if (sliceStart >= payload.size) {
                "bytes */${payload.size}"
            } else {
                "bytes $sliceStart-${payload.size - 1}/${payload.size}"
            }
        }

        override fun getContentLengthLong(): Long = (payload.size - sliceStart).toLong()

        override fun getInputStream(): InputStream =
            ByteArrayInputStream(payload, sliceStart, payload.size - sliceStart)

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
    }
}
