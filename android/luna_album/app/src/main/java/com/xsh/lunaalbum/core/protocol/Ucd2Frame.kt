// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.protocol

/**
 * UCD2 framing: word-fed checksum, frame encoding, and stream reassembly.
 *
 * Byte layout per protocol/ucd2-frame.md; ported from host/luna_ble_test/ucd2.py
 * (Apache-2.0, OpenInstaCine). The checksum is NOT CRC-32: accumulator starts at
 * 0xFFFFFFFF, each byte is XORed into the low byte, then four MSB-first table
 * rounds with polynomial 0x04C11DB7 run — no final XOR.
 *
 * Pure Kotlin (stdlib only) so JVM tests cover it and firmware ports can diff
 * it function-by-function. Scheme-3 crypto stays behind [FrameSealer] /
 * [FrameUnsealer] seams (see core/crypto/Scheme3.kt).
 */
object Ucd2 {
    val MAGIC: ByteArray = byteArrayOf(0x55, 0x43, 0x44, 0x32) // "UCD2"
    const val VERSION = 1
    const val HEADER_PLAIN = 12
    const val HEADER_SCHEME3 = 43
    const val TYPE_MESSAGE = 4
    const val TYPE_HEARTBEAT = 5

    /** Scheme-3 envelope extension bytes following the 12-byte outer header. */
    val EXT_SCHEME3: ByteArray = byteArrayOf(0x40.toByte(), 0x1d, 0x03)

    /** Max frame the reassembler accepts (NV12 thumbnails can reach ~2.76 MB for 1920x960 pano). */
    const val MAX_FRAME_SIZE = 4 * 1024 * 1024

    /** Inner header size (code u16 + content type u8 + identifier u32 + reserved u16). */
    const val MESSAGE_HEADER_OVERHEAD = 9

    /** Bit 31 set on request identifiers (response identifiers are bare). */
    const val REQUEST_FLAG = -0x80000000

    private const val POLYNOMIAL = 0x04C11DB7

    private val CHECKSUM_TABLE: IntArray = IntArray(256) { byte ->
        var value = byte shl 24
        repeat(8) {
            value = ((value shl 1) xor (if (value and -0x80000000 != 0) POLYNOMIAL else 0))
        }
        value
    }

    /** UCD2 word-fed checksum, four byte-table rounds per input byte. */
    fun checksum(data: ByteArray): Int {
        var value = -1 // 0xFFFFFFFF
        for (byte in data) {
            value = value xor (byte.toInt() and 0xFF)
            repeat(4) {
                value = ((value shl 8) xor CHECKSUM_TABLE[value ushr 24])
            }
        }
        return value
    }

    /** Empty type-5 heartbeat frame (session keepalive). */
    fun heartbeatPacket(sequence: Int): ByteArray {
        val header = byteArrayOf(
            0x55, 0x43, 0x44, 0x32, VERSION.toByte(), HEADER_PLAIN.toByte(),
            TYPE_HEARTBEAT.toByte(), sequence.toByte(),
        )
        val packet = header + ByteArray(4)
        return packet + checksum(packet).toLeBytes()
    }

    /** Assembles one plain type-4 message frame: 9-byte inner header + body. */
    fun encodePlainFrame(sequence: Int, code: Int, identifier: Int, body: ByteArray): ByteArray {
        val packet = plainHeader(sequence, Ucd2.packRequest(code, identifier, body).size) +
            Ucd2.packRequest(code, identifier, body)
        return packet + checksum(packet).toLeBytes()
    }

    /**
     * Assembles one scheme-3 encrypted frame. The [sealer] returns
     * `nonce(12) + tag(16) + ciphertext` for the given plaintext and AAD
     * (the 12-byte outer header carrying the plaintext length).
     */
    fun encodeEncryptedFrame(
        sequence: Int,
        code: Int,
        identifier: Int,
        body: ByteArray,
        sealer: FrameSealer,
    ): ByteArray {
        val inner = Ucd2.packRequest(code, identifier, body)
        val header = byteArrayOf(
            0x55, 0x43, 0x44, 0x32, VERSION.toByte(), HEADER_SCHEME3.toByte(),
            TYPE_MESSAGE.toByte(), sequence.toByte(),
        ) + inner.size.toLeBytes()
        val sealed = sealer.seal(inner, header) // nonce(12)+tag(16)+ciphertext
        val nonce = sealed.copyOfRange(0, 12)
        val tag = sealed.copyOfRange(12, 28)
        val ciphertext = sealed.copyOfRange(28, sealed.size)
        val packet = header + EXT_SCHEME3 + nonce + tag + ciphertext
        return packet + checksum(packet).toLeBytes()
    }

    private fun plainHeader(sequence: Int, payloadLength: Int): ByteArray = byteArrayOf(
        0x55, 0x43, 0x44, 0x32, VERSION.toByte(), HEADER_PLAIN.toByte(),
        TYPE_MESSAGE.toByte(), sequence.toByte(),
    ) + payloadLength.toLeBytes()

    fun packRequest(code: Int, identifier: Int, body: ByteArray): ByteArray {
        val head = ByteArray(9)
        head[0] = (code and 0xFF).toByte()
        head[1] = ((code ushr 8) and 0xFF).toByte()
        head[2] = 2 // content type: protobuf
        val tagged = identifier or REQUEST_FLAG
        head[3] = (tagged and 0xFF).toByte()
        head[4] = ((tagged ushr 8) and 0xFF).toByte()
        head[5] = ((tagged ushr 16) and 0xFF).toByte()
        head[6] = ((tagged ushr 24) and 0xFF).toByte()
        head[7] = 0
        head[8] = 0
        return head + body
    }

    private fun Int.toLeBytes(): ByteArray = byteArrayOf(
        (this and 0xFF).toByte(),
        ((this ushr 8) and 0xFF).toByte(),
        ((this ushr 16) and 0xFF).toByte(),
        ((this ushr 24) and 0xFF).toByte(),
    )
}

/** Seals a scheme-3 payload; implemented by core/crypto/Scheme3.kt. */
fun interface FrameSealer {
    /** Returns nonce(12) + tag(16) + ciphertext for [plaintext] authenticated by [aad]. */
    fun seal(plaintext: ByteArray, aad: ByteArray): ByteArray
}

/** Opens a scheme-3 payload; implemented by core/crypto/Scheme3.kt. */
fun interface FrameUnsealer {
    /** Plaintext from [ciphertextAndTag] (tag appended) authenticated by [aad]. */
    fun unseal(nonce: ByteArray, ciphertextAndTag: ByteArray, aad: ByteArray): ByteArray
}

/** One decoded type-4 message: 9-byte inner header plus protobuf body. */
data class Ucd2Message(
    val code: Int,
    val contentType: Int,
    val identifier: Int,
    val body: ByteArray,
)

/** One checksum-valid frame; payload may be plaintext or a scheme-3 envelope. */
class Frame internal constructor(val raw: ByteArray) {
    val frameType: Int = raw[6].toInt() and 0xFF
    val sequence: Int = raw[7].toInt() and 0xFF
    val headerLength: Int = raw[5].toInt() and 0xFF
    val payload: ByteArray = raw.copyOfRange(headerLength, raw.size - 4)

    val scheme3Encrypted: Boolean =
        headerLength == Ucd2.HEADER_SCHEME3 &&
            raw[12] == Ucd2.EXT_SCHEME3[0] &&
            raw[13] == Ucd2.EXT_SCHEME3[1] &&
            raw[14] == Ucd2.EXT_SCHEME3[2]

    /** Plain type-4 message, or null for heartbeat/other non-message frames. */
    fun plainMessage(): Ucd2Message? {
        if (frameType != Ucd2.TYPE_MESSAGE || headerLength != Ucd2.HEADER_PLAIN) return null
        return parseMessage(payload)
    }

    /** Decrypts a scheme-3 frame through [unsealer]; null for non-message frames. */
    @Suppress("ReturnCount") // early-exit chain mirrors ucd2.decode_message
    fun decryptMessage(unsealer: FrameUnsealer): Ucd2Message? {
        if (frameType != Ucd2.TYPE_MESSAGE) return null
        if (!scheme3Encrypted) return plainMessage()
        val nonce = raw.copyOfRange(15, 27)
        val tag = raw.copyOfRange(27, 43)
        val plaintext = unsealer.unseal(nonce, payload + tag, raw.copyOfRange(0, 12))
        return parseMessage(plaintext)
    }

    private fun parseMessage(data: ByteArray): Ucd2Message? {
        if (data.size < 9) return null
        val code = (data[0].toInt() and 0xFF) or ((data[1].toInt() and 0xFF) shl 8)
        val contentType = data[2].toInt() and 0xFF
        val tagged = (data[3].toInt() and 0xFF) or
            ((data[4].toInt() and 0xFF) shl 8) or
            ((data[5].toInt() and 0xFF) shl 16) or
            ((data[6].toInt() and 0xFF) shl 24)
        return Ucd2Message(code, contentType, tagged and 0x3FFFFFFF, data.copyOfRange(9, data.size))
    }
}

/**
 * Reassembles one ordered directional stream from arbitrary TCP/BLE chunking;
 * resyncs on the magic, validates version/header size/checksum, and discards
 * bad bytes one at a time. Reset per connection.
 */
class Reassembler(private val maxFrameSize: Int = Ucd2.MAX_FRAME_SIZE) {
    init {
        require(maxFrameSize >= 16) { "Frame size limit must allow the minimum UCD2 frame." }
    }

    private var pending = ByteArrayDeque()
    var badChecksums: Int = 0
        private set
    var rejectedHeaders: Int = 0
        private set

    /** Resets state for a fresh connection. */
    fun reset() {
        pending = ByteArrayDeque()
        badChecksums = 0
        rejectedHeaders = 0
    }

    @Suppress("LoopWithTooManyJumpStatements") // resync state machine: drop/resync/accept
    fun feed(chunk: ByteArray): List<Frame> {
        pending.append(chunk)
        val frames = mutableListOf<Frame>()
        while (pending.size >= 4) {
            val start = pending.indexOfMagic()
            if (start < 0) {
                pending.dropFirst(pending.size - 3)
                break
            }
            if (start > 0) pending.dropFirst(start)
            if (pending.size < 12) break
            val headerLength = pending[5].toInt() and 0xFF
            val payloadLength = pending.leIntAt(8)
            val total = headerLength + payloadLength + 4
            val versionOk = (pending[4].toInt() and 0xFF) == Ucd2.VERSION
            if (!versionOk || headerLength < Ucd2.HEADER_PLAIN || total > maxFrameSize) {
                rejectedHeaders++
                pending.dropFirst(1)
                continue
            }
            if (pending.size < total) break
            val raw = pending.takeFirst(total)
            val expected = leIntAt(raw, raw.size - 4)
            if (Ucd2.checksum(raw.copyOfRange(0, raw.size - 4)) != expected) {
                badChecksums++
                pending.prepend(raw.copyOfRange(1, raw.size)) // resync one byte forward
                continue
            }
            frames.add(Frame(raw))
        }
        return frames
    }

    private fun leIntAt(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
}

/** Minimal growable byte buffer with front operations, for the resync loop. */
private class ByteArrayDeque(initialCapacity: Int = 4096) {
    private var buf = ByteArray(initialCapacity)
    private var head = 0
    private var tail = 0

    val size: Int get() = tail - head

    operator fun get(index: Int): Byte = buf[head + index]

    fun append(bytes: ByteArray) {
        ensureCapacity(bytes.size)
        bytes.copyInto(buf, tail)
        tail += bytes.size
    }

    fun indexOfMagic(): Int {
        for (i in 0 until size - 3) {
            if (this[i] == Ucd2.MAGIC[0] && this[i + 1] == Ucd2.MAGIC[1] &&
                this[i + 2] == Ucd2.MAGIC[2] && this[i + 3] == Ucd2.MAGIC[3]
            ) {
                return i
            }
        }
        return -1
    }

    fun leIntAt(offset: Int): Int = (this[offset].toInt() and 0xFF) or
        ((this[offset + 1].toInt() and 0xFF) shl 8) or
        ((this[offset + 2].toInt() and 0xFF) shl 16) or
        ((this[offset + 3].toInt() and 0xFF) shl 24)

    fun dropFirst(count: Int) {
        head += count
        if (head == tail) {
            head = 0
            tail = 0
        }
    }

    fun takeFirst(count: Int): ByteArray {
        val out = buf.copyOfRange(head, head + count)
        head += count
        if (head == tail) {
            head = 0
            tail = 0
        }
        return out
    }

    fun prepend(bytes: ByteArray) {
        ensureCapacity(bytes.size)
        // shift existing content right, then place [bytes] at the front
        buf.copyInto(buf, head + bytes.size, head, tail)
        bytes.copyInto(buf, head)
        tail += bytes.size
    }

    private fun ensureCapacity(extra: Int) {
        if (tail + extra <= buf.size) return
        val needed = head + size + extra
        val grown = ByteArray(maxOf(buf.size * 2, needed))
        buf.copyInto(grown, 0, head, tail)
        tail -= head
        head = 0
        buf = grown
    }
}
