// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FR-016 一键选择语义：全选排除已下载；选同天替换为同天未下载。 */
class MediaSelectionTest {

    private val files = listOf(
        file("v1", "12-08", undownloaded = true),
        file("p1", "12-08", undownloaded = false),
        file("v2", "12-07", undownloaded = true),
        file("p2", "12-07", undownloaded = true),
        file("v3", "12-06", undownloaded = true),
    )

    @Test
    fun `FR-016 全选只含未下载文件`() {
        val selected = MediaSelection.selectAllUndownloaded(files)
        assertEquals(setOf("v1", "v2", "p2", "v3"), selected)
        assertTrue("p1" !in selected)
    }

    @Test
    fun `FR-016 选同天替换其它日期并排除已下载`() {
        // 已选 v1（12-08，未下载）→ 同天未下载只有 v1（p1 已下载被排除）
        val selected = MediaSelection.selectSameDay(files, anchorId = "v1")
        assertEquals(setOf("v1"), selected)
        // 换锚到 v2（12-07）→ 同天未下载 v2 + p2
        assertEquals(setOf("v2", "p2"), MediaSelection.selectSameDay(files, anchorId = "v2"))
    }

    @Test
    fun `FR-016 未知锚点返回空集`() {
        assertTrue(MediaSelection.selectSameDay(files, anchorId = "nope").isEmpty())
    }

    @Test
    fun `FR-015 长按滑动正向与反向连续选择且回滑自动取消`() {
        // 起拖 0 → 滑到 3：连续选中 0..3
        val forward = MediaSelection.applyDragRange(
            files = files,
            baseSelected = emptySet(),
            anchorIndex = 0,
            currentIndex = 3,
            addMode = true,
        )
        assertEquals(setOf("v1", "p1", "v2", "p2"), forward)

        // 手指回滑到 1：2、3 自动取消，仅保留 0..1
        val shrunk = MediaSelection.applyDragRange(
            files = files,
            baseSelected = emptySet(),
            anchorIndex = 0,
            currentIndex = 1,
            addMode = true,
        )
        assertEquals(setOf("v1", "p1"), shrunk)

        // 从 4 反向滑到 2：选中 2..4
        val backward = MediaSelection.applyDragRange(
            files = files,
            baseSelected = emptySet(),
            anchorIndex = 4,
            currentIndex = 2,
            addMode = true,
        )
        assertEquals(setOf("v2", "p2", "v3"), backward)
    }

    @Test
    fun `FR-015 已选磁贴起拖滑动为连续去选且保留区间外已选`() {
        val base = setOf("v1", "p1", "v2", "p2", "v3")
        val removed = MediaSelection.applyDragRange(
            files = files,
            baseSelected = base,
            anchorIndex = 3,
            currentIndex = 1,
            addMode = false,
        )
        assertEquals(setOf("v1", "v3"), removed)
    }

    private fun file(id: String, day: String, undownloaded: Boolean) = CameraFile(
        id = id,
        kind = MediaKind.VIDEO,
        uri = "/storage_internal/DCIM/Camera01/$id.mp4",
        day = day,
        caption = "$day · 1.0G",
        duration = "01:00",
        sizeBytes = 1_000_000_000L,
        status = if (undownloaded) DownloadStatus.Undownloaded else DownloadStatus.Downloaded,
    )
}
