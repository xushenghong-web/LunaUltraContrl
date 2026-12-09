// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.media

/**
 * Pure selection helpers for the album grid (FR-015/FR-016). Keeping them
 * free of Android deps makes the one-button semantics ("全选" ⇄ "选同天",
 * both excluding already-downloaded files) JVM-unit-testable.
 */
object MediaSelection {

    /** FR-016: with nothing selected → all undownloaded files. */
    fun selectAllUndownloaded(files: List<CameraFile>): Set<String> =
        files.filter { it.status == DownloadStatus.Undownloaded }.map { it.id }.toSet()

    /**
     * FR-016: with ≥1 selected → REPLACE the selection with the undownloaded
     * files of the SAME day as the given anchor file.
     */
    fun selectSameDay(files: List<CameraFile>, anchorId: String): Set<String> {
        val anchor = files.firstOrNull { it.id == anchorId } ?: return emptySet()
        return files.filter {
            it.day == anchor.day && it.status == DownloadStatus.Undownloaded
        }.map { it.id }.toSet()
    }
}
