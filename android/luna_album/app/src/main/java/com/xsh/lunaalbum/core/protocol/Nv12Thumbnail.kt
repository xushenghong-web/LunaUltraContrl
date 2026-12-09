// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: BT.709 YUV->RGB fixed-point coefficients and 40-byte
// cmd-11 header layout (field-calibrated 2026-12-09 on fw v1.2.7)
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.protocol

/**
 * Decoder for Luna Ultra cmd 11 (`GET_FILE_EXTRA`, extra_type=2) raw NV12
 * thumbnails (FR-006).
 *
 * Wire header layout field-calibrated on fw v1.2.7 (2026-12-09):
 * - `[0..3]`   u32 LE version (`1`)
 * - `[4..7]`   u32 LE total payload bytes including 40-byte header
 * - `[16..19]` u32 LE width (e.g. 1280 for video, 1024 for photo, 1920 for pano)
 * - `[20..23]` u32 LE height (e.g. 720 for video, 768 for photo, 960 for pano)
 * - `[40..]`   NV12 pixels (Y plane `w*h`, followed by interleaved UV plane `w*h/2`)
 *
 * Converts directly with BT.709 limited-range integer math (avoiding Android
 * `YuvImage`'s hardcoded BT.601 color shift) and optionally downsamples on the
 * fly to [maxEdge] for fast grid rendering.
 */
object Nv12Thumbnail {

    const val HEADER_BYTES = 40
    private const val WIDTH_OFFSET = 16
    private const val HEIGHT_OFFSET = 20
    private const val MAX_DIM = 4096

    /**
     * Parses and decodes a raw cmd-11 payload into ARGB pixels, downsampling by
     * an integer stride so the longer edge is at most [maxEdge] (0 = full size).
     * Returns null when the payload is truncated or has invalid dimensions.
     */
    fun decode(raw: ByteArray, maxEdge: Int = 420): DecodedThumbnail? {
        val srcW = if (raw.size >= HEADER_BYTES) leInt(raw, WIDTH_OFFSET) else 0
        val srcH = if (raw.size >= HEADER_BYTES) leInt(raw, HEIGHT_OFFSET) else 0
        val validDims = srcW in 2..MAX_DIM && srcH in 2..MAX_DIM && srcW % 2 == 0 && srcH % 2 == 0
        val yBytes = srcW.toLong() * srcH.toLong()
        val needed = HEADER_BYTES.toLong() + yBytes + yBytes / 2L
        if (!validDims || raw.size.toLong() < needed) return null

        val step = computeStep(srcW, srcH, maxEdge)
        val outW = (srcW + step - 1) / step
        val outH = (srcH + step - 1) / step
        val pixels = IntArray(outW * outH)
        val uvBase = HEADER_BYTES + srcW * srcH

        var outIdx = 0
        for (oy in 0 until outH) {
            val sy = oy * step
            val yRow = HEADER_BYTES + sy * srcW
            val uvRow = uvBase + (sy ushr 1) * srcW
            for (ox in 0 until outW) {
                val sx = ox * step
                val yVal = raw[yRow + sx].toInt() and 0xFF
                val uvIdx = uvRow + (sx and 1.inv())
                val uVal = raw[uvIdx].toInt() and 0xFF
                val vVal = raw[uvIdx + 1].toInt() and 0xFF
                pixels[outIdx++] = yuv709ToArgb(yVal, uVal, vVal)
            }
        }
        return DecodedThumbnail(outW, outH, pixels)
    }

    /** BT.709 limited-range fixed-point conversion (scaled by 1024). */
    private fun yuv709ToArgb(yRaw: Int, uRaw: Int, vRaw: Int): Int {
        val c = (yRaw - 16).coerceAtLeast(0) * 1192
        val d = uRaw - 128
        val e = vRaw - 128
        val r = ((c + 1836 * e + 512) shr 10).coerceIn(0, 255)
        val g = ((c - 218 * d - 546 * e + 512) shr 10).coerceIn(0, 255)
        val b = ((c + 2163 * d + 512) shr 10).coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun computeStep(srcW: Int, srcH: Int, maxEdge: Int): Int {
        if (maxEdge <= 0) return 1
        val longest = maxOf(srcW, srcH)
        return ((longest + maxEdge - 1) / maxEdge).coerceAtLeast(1)
    }

    private fun leInt(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
}

/** Decoded thumbnail pixels ready for Android Bitmap creation (pure Kotlin). */
data class DecodedThumbnail(
    val width: Int,
    val height: Int,
    val argb: IntArray,
)
