// Kotlin guideline compliant (android-kotlin-standard)
// index/format literals are nginx listing layout constants documented in
// protocol/media.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.media

/**
 * nginx directory-index parser (FR-004 main channel).
 *
 * The camera serves `GET http://192.168.42.1/storage_internal/DCIM/Camera01/`
 * as a plain nginx HTML listing (upstream insta360-luna-downloader verified
 * the format live): `<a href="name">name</a>  date time size` rows with
 * `dd-MMM-yyyy` dates, K/M/G sizes. Pure Kotlin, zero Android deps, so the
 * parser is JVM-unit-testable with a captured fixture.
 */
object NginxIndexParser {

    private const val ROW_PATTERN =
        """<a href="(?<href>[^"]+)">(?<name>[^<]+)</a>\s+""" +
            """(?<date>\d{2}-[A-Za-z]{3}-\d{4})\s+(?<time>\d{2}:\d{2})\s+(?<size>\S+)"""

    private val ROW = Regex(ROW_PATTERN, RegexOption.IGNORE_CASE)

    /**
     * Parses an nginx index page into camera files, newest first (FR-004:
     * shooting time descending; nginx lists ascending, so we reverse by a
     * sortable `yyyy-MM-dd HH:mm` key built from the row's date+time).
     * Parent-directory entries (`../`) are skipped.
     */
    fun parse(html: String, baseUrl: String): List<CameraFile> =
        ROW.findAll(html).mapNotNull { match ->
            val name = match.groups["name"]!!.value.trim()
            if (name == "../" || name == "..") return@mapNotNull null
            val date = match.groups["date"]!!.value
            val time = match.groups["time"]!!.value
            val size = match.groups["size"]!!.value
            val sizeBytes = parseSize(size) ?: return@mapNotNull null
            val month = monthNumber(date.substring(3, 6)) ?: return@mapNotNull null
            val dayLabel = "%02d-%02d".format(month, date.take(2).toInt())
            val sortKey = "${date.takeLast(4)}-%02d-%02d %s".format(month, date.take(2).toInt(), time)
            Row(sortKey, toFile(name, dayLabel, sizeBytes, baseUrl))
        }.toList().sortedByDescending { it.sortKey }.map { it.file }

    private data class Row(val sortKey: String, val file: CameraFile)

    private fun toFile(name: String, dayLabel: String, sizeBytes: Long, baseUrl: String): CameraFile {
        val kind = when (name.substringAfterLast('.', "").lowercase()) {
            "mp4", "lrv" -> MediaKind.VIDEO
            "jpg", "jpeg" -> MediaKind.PHOTO
            else -> MediaKind.FILE
        }
        return CameraFile(
            id = name,
            kind = kind,
            uri = baseUrl.trimEnd('/') + '/' + name,
            day = dayLabel,
            caption = "$dayLabel · ${formatSize(sizeBytes)}",
            duration = "",
            sizeBytes = sizeBytes,
            status = DownloadStatus.Undownloaded,
        )
    }

    /** `8.4K`/`11M`/`1.8G` → bytes (nginx has no byte-exact column). */
    internal fun parseSize(size: String): Long? {
        val value = size.dropLast(1).toDoubleOrNull() ?: return null
        return when (size.lastOrNull()?.uppercaseChar()) {
            'K' -> (value * KB).toLong()
            'M' -> (value * MB).toLong()
            'G' -> (value * GB).toLong()
            else -> null
        }
    }

    private fun monthNumber(mon: String): Int? {
        val index = MONTHS.indexOf(mon.lowercase())
        return if (index >= 0) index + 1 else null
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= GB -> sizeLabel("G", bytes.toDouble() / GB)
        bytes >= MB -> sizeLabel("M", bytes.toDouble() / MB)
        bytes >= KB -> sizeLabel("K", bytes.toDouble() / KB)
        else -> bytes.toString()
    }

    private fun sizeLabel(unit: String, value: Double): String {
        val pattern = if (value >= 10) "%.0f" else "%.1f"
        return pattern.format(value) + unit
    }

    private const val KB = 1024.0
    private const val MB = 1024.0 * KB
    private const val GB = 1024.0 * MB
    private val MONTHS = listOf(
        "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec",
    )
}
