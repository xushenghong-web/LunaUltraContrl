// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.core.protocol

/**
 * Minimal protobuf wire codec: the subset Luna uses (varint, 64/32-bit fixed,
 * length-delimited). Bodies are proto3 on the wire; default values are omitted,
 * so an absent field is not zero. Ported from host/luna_ble_test/proto.py.
 *
 * Pure Kotlin; the typed accessors ([oneLong]/[oneBytes]/[oneFloat]) replace the
 * Python `one()` catch-all with explicit wire-type expectations.
 */
object Proto {

    // ---- writer ----

    fun varint(value: Long): ByteArray {
        var v = value
        val out = ByteArray(10)
        var index = 0
        while (v > 127) {
            out[index++] = ((v and 127) or 128).toByte()
            v = v ushr 7
        }
        out[index++] = v.toByte()
        return out.copyOf(index)
    }

    fun tag(field: Int, wire: Int): ByteArray = varint(((field.toLong() shl 3) or wire.toLong()))

    fun integer(field: Int, value: Long): ByteArray = tag(field, WIRE_VARINT) + varint(value)

    fun integer(field: Int, value: Int): ByteArray = integer(field, value.toLong())

    fun blob(field: Int, value: ByteArray): ByteArray =
        tag(field, WIRE_LEN) + varint(value.size.toLong()) + value

    fun fixed32(field: Int, value: Float): ByteArray {
        val bits = value.toRawBits()
        return tag(field, WIRE_FIXED32) + byteArrayOf(
            (bits and 0xFF).toByte(),
            ((bits ushr 8) and 0xFF).toByte(),
            ((bits ushr 16) and 0xFF).toByte(),
            ((bits ushr 24) and 0xFF).toByte(),
        )
    }

    /** GetOptions body: repeated field 1 = requested option type numbers. */
    fun optionsBody(numbers: List<Int>): ByteArray {
        require(numbers.isNotEmpty()) { "GetOptions requires option type numbers" }
        return numbers.fold(ByteArray(0)) { acc, n -> acc + integer(1, n.toLong()) }
    }

    // ---- reader ----

    data class ProtoField(val number: Int, val wire: Int, val longValue: Long, val bytes: ByteArray)

    /** Parses every field; throws [MalformedProtoException] on truncation. */
    @Suppress("ThrowsCount") // every throw site mirrors one Python ValueError site
    fun fields(data: ByteArray): List<ProtoField> {
        val result = mutableListOf<ProtoField>()
        var offset = 0
        while (offset < data.size) {
            val tagged = readVarint(data, offset)
            offset = tagged.second
            val field = (tagged.first ushr 3).toInt()
            val wire = (tagged.first and 7).toInt()
            if (field !in 1 until (1 shl 29)) {
                throw MalformedProtoException("Invalid protobuf field number")
            }
            when (wire) {
                WIRE_VARINT -> {
                    val value = readVarint(data, offset)
                    offset = value.second
                    result.add(ProtoField(field, wire, value.first, ByteArray(0)))
                }
                WIRE_FIXED64 -> {
                    if (offset + 8 > data.size) throw MalformedProtoException("Truncated protobuf field")
                    result.add(ProtoField(field, wire, 0, data.copyOfRange(offset, offset + 8)))
                    offset += 8
                }
                WIRE_LEN -> {
                    val size = readVarint(data, offset)
                    offset = size.second
                    if (offset + size.first > data.size) {
                        throw MalformedProtoException("Truncated protobuf field")
                    }
                    result.add(
                        ProtoField(field, wire, 0, data.copyOfRange(offset, (offset + size.first).toInt())),
                    )
                    offset += size.first.toInt()
                }
                WIRE_FIXED32 -> {
                    if (offset + 4 > data.size) throw MalformedProtoException("Truncated protobuf field")
                    result.add(ProtoField(field, wire, 0, data.copyOfRange(offset, offset + 4)))
                    offset += 4
                }
                else -> throw MalformedProtoException("Unsupported protobuf wire type $wire")
            }
        }
        return result
    }

    /** Singular varint field: the last occurrence wins; [default] when absent. */
    fun oneLong(data: ByteArray, number: Int, default: Long = 0): Long =
        fields(data).lastOrNull { it.number == number && it.wire == WIRE_VARINT }?.longValue ?: default

    /** Singular length-delimited field (nested message / string / bytes). */
    fun oneBytes(data: ByteArray, number: Int): ByteArray? =
        fields(data).lastOrNull { it.number == number && it.wire == WIRE_LEN }?.bytes

    /** Singular fixed32 float field (little-endian IEEE 754 bits). */
    fun oneFloat(data: ByteArray, number: Int): Float? =
        fields(data).lastOrNull { it.number == number && it.wire == WIRE_FIXED32 }?.bytes
            ?.let { bytes ->
                val bits = (bytes[0].toInt() and 0xFF) or
                    ((bytes[1].toInt() and 0xFF) shl 8) or
                    ((bytes[2].toInt() and 0xFF) shl 16) or
                    ((bytes[3].toInt() and 0xFF) shl 24)
                Float.fromBits(bits)
            }

    /**
     * Parses the capability-query reply: repeated field 1, varint or packed.
     * Ported from proto.encryption_schemes.
     */
    fun encryptionSchemes(data: ByteArray): List<Int> {
        val result = mutableListOf<Int>()
        for (field in fields(data)) {
            if (field.number != 1) continue
            when (field.wire) {
                WIRE_VARINT -> result.add(field.longValue.toInt())
                WIRE_LEN -> {
                    var offset = 0
                    while (offset < field.bytes.size) {
                        val scheme = readVarint(field.bytes, offset)
                        offset = scheme.second
                        result.add(scheme.first.toInt())
                    }
                }
                else -> throw MalformedProtoException("Invalid encryption-capability field")
            }
        }
        return result
    }

    @Suppress("ThrowsCount") // mirrors proto.read_varint error sites
    private fun readVarint(data: ByteArray, startOffset: Int): Pair<Long, Int> {
        var value = 0L
        var offset = startOffset
        var shift = 0
        while (true) {
            if (offset >= data.size) throw MalformedProtoException("Truncated varint")
            val byte = data[offset].toInt() and 0xFF
            offset++
            if (shift == 63 && byte > 1) throw MalformedProtoException("Varint overflow")
            value = value or ((byte.toLong() and 127) shl shift)
            if (byte and 128 == 0) return value to offset
            shift += 7
            if (shift >= 70) throw MalformedProtoException("Varint overflow")
        }
    }

    const val WIRE_VARINT = 0
    const val WIRE_FIXED64 = 1
    const val WIRE_LEN = 2
    const val WIRE_FIXED32 = 5
}

/** Malformed protobuf input; callers map it to AppError.Parse. */
class MalformedProtoException(message: String) : Exception(message)
