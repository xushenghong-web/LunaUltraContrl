// Kotlin guideline compliant (android-kotlin-standard)
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.feature.motion

/**
 * Minimal HID report-descriptor parser + packed value decoder for the Android
 * Head Tracker profile on the Sony headphones (HID over GATT). Ported from
 * sony-head-tracker's hid_descriptor.cpp (Apache-2.0) plus an item parser for
 * the Report Map bytes — the Android GATT stack exposes the raw descriptor,
 * unlike Windows' preparsed data.
 *
 * Only the subset the head tracker uses is supported: global items
 * (usage page, logical/physical min-max, unit exponent, report size/id/count),
 * local usages, main Input/Output/Feature items, collections and push/pop.
 */
object HidReportDescriptor {

    /** One decoded field of an Input/Output/Feature report. */
    data class HidField(
        val usagePage: Int,
        val usage: Int, // array fields: UsageMin (vector values follow in packed order)
        val reportId: Int,
        val bitSize: Int,
        val reportCount: Int,
        val bitOffset: Int,
        val isInput: Boolean,
        val isData: Boolean,
        val isVariable: Boolean,
        val logicalMin: Int,
        val logicalMax: Int,
        val physicalMin: Int,
        val physicalMax: Int,
        val unitExponent: Int,
    )

    data class ParsedReportMap(
        val fields: List<HidField>,
        val inputReportByteLength: Int,
    )

    // HID report-descriptor state machine mirrors the wire item grammar
    // 1:1 (global/local/main items); the structural suppressions keep the
    // parser a single verifiable block, exactly like the C++ reference.
    @Suppress(
        "LongMethod",
        "CyclomaticComplexMethod",
        "NestedBlockDepth",
        "ReturnCount",
    )
    fun parse(reportMap: ByteArray): ParsedReportMap {
        val fields = mutableListOf<HidField>()
        var bitOffset = 0
        var inputBitLength = 0

        var usagePage = 0
        var reportId = 0
        var reportSize = 0
        var reportCount = 0
        var logicalMin = 0
        var logicalMax = 0
        var physicalMin = 0
        var physicalMax = 0
        var unitExponent = 0
        var usages = mutableListOf<Int>()
        var usageIsRange = false
        var usageMin = 0
        var usageMax = 0

        var i = 0
        while (i < reportMap.size) {
            val prefix = reportMap[i].toInt() and 0xFF
            val tag = (prefix shr 4) and 0x0F
            val type = (prefix shr 2) and 0x03
            val sizeCode = prefix and 0x03
            val size = intArrayOf(0, 1, 2, 4)[sizeCode]
            var value: Long = 0
            for (b in 0 until size) {
                if (i + 1 + b < reportMap.size) {
                    value = value or ((reportMap[i + 1 + b].toLong() and 0xFF) shl (8 * b))
                }
            }
            i += 1 + size
            val signed = if (size == 4) value.toInt() else signExtend(value, size)

            when (type) {
                1 -> when (tag) { // global
                    0 -> usagePage = signed.toInt()
                    1 -> logicalMin = signed.toInt()
                    2 -> logicalMax = signed.toInt()
                    3 -> physicalMin = signed.toInt()
                    4 -> physicalMax = signed.toInt()
                    5 -> unitExponent = signed.toInt()
                    7 -> reportSize = signed.toInt()
                    8 -> reportId = signed.toInt()
                    9 -> reportCount = signed.toInt()
                }
                2 -> when (tag) { // local
                    0 -> { // usage (single, or extended 32-bit)
                        if (size == 4) {
                            usageIsRange = true
                            usageMin = ((value shr 16) and 0xFFFF).toInt()
                            usageMax = (value and 0xFFFF).toInt()
                        } else {
                            usageIsRange = false
                            usages.add(signed.toInt())
                        }
                    }
                    1 -> { // usage min
                        usageIsRange = true
                        usageMin = signed.toInt()
                    }
                    2 -> { // usage max
                        usageIsRange = true
                        usageMax = signed.toInt()
                    }
                }
                0 -> when (tag) { // main: input 8 / output 9 / feature B
                    8, 9, 0x0B -> {
                        val isData = (value and 0x01L) == 0L
                        val isVariable = (value and 0x02L) != 0L
                        val isInput = tag == 8
                        if (isData && usages.isNotEmpty()) {
                            val fieldUsages = if (usageIsRange) {
                                listOf(usageMin)
                            } else {
                                usages.toList()
                            }
                            fieldUsages.forEach { usage ->
                                fields.add(
                                    HidField(
                                        usagePage = usagePage,
                                        usage = usage,
                                        reportId = reportId,
                                        bitSize = reportSize,
                                        reportCount = reportCount,
                                        bitOffset = bitOffset,
                                        isInput = isInput,
                                        isData = isData,
                                        isVariable = isVariable,
                                        logicalMin = logicalMin,
                                        logicalMax = logicalMax,
                                        physicalMin = physicalMin,
                                        physicalMax = physicalMax,
                                        unitExponent = unitExponent,
                                    ),
                                )
                            }
                        }
                        val bits = reportSize * reportCount
                        if (isInput) {
                            bitOffset += bits
                            inputBitLength = (bitOffset + 7) / 8
                        }
                        usages = mutableListOf()
                        usageIsRange = false
                    }
                    0x0A -> { // collection start: reset local usages
                        usages = mutableListOf()
                        usageIsRange = false
                    }
                }
            }
        }
        return ParsedReportMap(fields, inputBitLength)
    }

    /** Decodes a packed array field (rotation vector etc.) into doubles. */
    @Suppress("LongMethod")
    fun decodePacked(packed: ByteArray, field: HidField): List<Double> {
        val result = mutableListOf<Double>()
        if (field.bitSize <= 0 || field.bitSize > 63) return result
        val mask = (1L shl field.bitSize) - 1
        for (index in 0 until field.reportCount) {
            val offset = index * field.bitSize
            val shift = (offset % 8)
            val byteIndex = offset / 8
            var chunk = 0L
            if (byteIndex + 8 <= packed.size) {
                for (b in 0 until 8) {
                    chunk = chunk or ((packed[byteIndex + b].toLong() and 0xFF) shl (8 * b))
                }
            } else if (byteIndex < packed.size) {
                for (b in 0 until packed.size - byteIndex) {
                    chunk = chunk or ((packed[byteIndex + b].toLong() and 0xFF) shl (8 * b))
                }
            }
            var raw = chunk shr shift
            if (shift != 0 && byteIndex + 8 < packed.size) {
                raw = raw or ((packed[byteIndex + 8].toLong() and 0xFF) shl (64 - shift))
            }
            raw = raw and mask
            var value = raw
            if (field.logicalMin < 0) {
                val sign = 1L shl (field.bitSize - 1)
                value = (raw xor sign) - sign
            }
            result.add(
                descriptorScale(
                    value,
                    field.logicalMin,
                    field.logicalMax,
                    field.physicalMin,
                    field.physicalMax,
                    field.unitExponent,
                ),
            )
        }
        return result
    }

    /** Logical-to-physical scaling with the HID unit exponent. */
    @Suppress("LongParameterList") // mirrors the HID descriptor field tuple
    fun descriptorScale(raw: Long, lmin: Int, lmax: Int, pmin: Int, pmax: Int, exponent: Int): Double {
        if (lmax == lmin || (pmax == 0 && pmin == 0)) return raw.toDouble()
        val fraction = (raw - lmin).toDouble() / (lmax - lmin).toDouble()
        val scaled = pmin + fraction * (pmax - pmin)
        return scaled * pow10(exponent)
    }

    private fun pow10(exponent: Int): Double {
        var result = 1.0
        repeat(if (exponent >= 0) exponent else -exponent) {
            result = if (exponent >= 0) result * 10.0 else result / 10.0
        }
        return result
    }

    private fun signExtend(value: Long, bytes: Int): Int = when (bytes) {
        4 -> value.toInt()
        else -> {
            val bits = bytes * 8
            val sign = 1L shl (bits - 1)
            val mask = (1L shl bits) - 1
            val v = value and mask
            ((v xor sign) - sign).toInt()
        }
    }
}
