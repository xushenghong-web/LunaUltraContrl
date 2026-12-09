// Kotlin guideline compliant (android-kotlin-standard)
// field 9/10 and offset literals are wire-layout constants field-calibrated
// against appdev/test/calib_cmd38.bin — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.media
import com.xsh.lunaalbum.core.protocol.Proto

/**
 * cmd 38 GET_FILEINFO_LIST reply parser (FR-004 enhanced channel).
 *
 * Wire shape field-calibrated against firmware 1.2.7 on 2026-12-09
 * (appdev/test/calib_cmd38.bin, 22 entries, reply to an EMPTY request body):
 * top-level field 1 repeats per file; entry field 1 = camera path string
 * (`/storage_internal/DCIM/Camera01/VID_....mp4`), entry field 2 = metadata
 * message whose field 9 = byte size and field 10 = duration in seconds
 * (absent for photos). Day/label are derived from the filename timestamp.
 */
object Ucd2ListParser {

    /** Parses the cmd 38 reply body; newest first (camera lists oldest first). */
    fun parse(body: ByteArray): List<CameraFile> {
        val files = Proto.fields(body)
            .filter { it.number == 1 && it.wire == Proto.WIRE_LEN }
            .mapNotNull(::parseEntry)
        return files.asReversed()
    }

    private fun parseEntry(entry: com.xsh.lunaalbum.core.protocol.Proto.ProtoField): CameraFile? {
        var path: String? = null
        var metadata = ByteArray(0)
        for (field in Proto.fields(entry.bytes)) {
            when {
                field.number == 1 && field.wire == Proto.WIRE_LEN -> path = field.bytes.toString(Charsets.UTF_8)
                field.number == 2 && field.wire == Proto.WIRE_LEN -> metadata = field.bytes
            }
        }
        val cameraPath = path ?: return null
        val (sizeBytes, durationSeconds) = parseMetadata(metadata)
        val name = cameraPath.substringAfterLast('/')
        return CameraFile(
            id = name,
            kind = kindOf(name),
            uri = cameraPath,
            day = dayOf(name),
            caption = "${dayOf(name)} · ${formatSize(sizeBytes)}",
            duration = formatDuration(durationSeconds),
            sizeBytes = sizeBytes,
            status = DownloadStatus.Undownloaded,
        )
    }

    /** Metadata message: field 9 = byte size, field 10 = duration seconds. */
    private fun parseMetadata(metadata: ByteArray): Pair<Long, Long> {
        var sizeBytes = 0L
        var durationSeconds = 0L
        for (field in Proto.fields(metadata)) {
            when {
                field.number == 9 && field.wire == Proto.WIRE_VARINT -> sizeBytes = field.longValue
                field.number == 10 && field.wire == Proto.WIRE_VARINT -> durationSeconds = field.longValue
            }
        }
        return sizeBytes to durationSeconds
    }

    private fun kindOf(name: String): MediaKind = when (name.substringAfterLast('.', "").lowercase()) {
        "mp4", "lrv" -> MediaKind.VIDEO
        "jpg", "jpeg" -> MediaKind.PHOTO
        else -> MediaKind.FILE
    }

    /** VID_20261206_100940_001.mp4 → "12-06"（拍摄日期标签，FR-016 同天键）. */
    private fun dayOf(name: String): String {
        val match = Regex("_(\\d{8})_").find(name) ?: return name.takeLast(8)
        val stamp = match.groupValues[1]
        return "${stamp.substring(4, 6)}-${stamp.substring(6, 8)}"
    }

    private fun formatDuration(seconds: Long): String =
        if (seconds <= 0) "" else "%d:%02d".format(seconds / 60, seconds % 60)

    private fun formatSize(bytes: Long): String = when {
        bytes >= GB -> "%.1fG".format(bytes.toDouble() / GB)
        bytes >= MB -> "%.1fM".format(bytes.toDouble() / MB)
        bytes >= KB -> "%.1fK".format(bytes.toDouble() / KB)
        else -> bytes.toString()
    }

    private const val KB = 1024.0
    private const val MB = 1024.0 * KB
    private const val GB = 1024.0 * MB
}
