// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.core.crypto
import com.xsh.lunamotion.core.protocol.FrameSealer
import com.xsh.lunamotion.core.protocol.FrameUnsealer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Scheme-3 session crypto: ephemeral P-256 ECDH, HKDF-SHA256 key derivation,
 * AES-128-GCM framing. Ported from host/luna_ble_test/crypto.py (Apache-2.0,
 * OpenInstaCine luna_wire.py).
 *
 * Keys are per-connection ephemeral and never persisted. Pure JVM
 * (javax.crypto / java.security) so JVM tests cover the full seal/open path.
 */
object Scheme3 {
    const val SCHEME_ID = 3

    /** Key-exchange success code: the camera reports success as 1, not 0. */
    const val ENCRYPT_ERROR_NONE = 1L

    private val HKDF_SALT = "UCD2-ENCRYPT".toByteArray(Charsets.US_ASCII)
    private val HKDF_INFO = "AES-SESSION-KEY".toByteArray(Charsets.US_ASCII)

    /** X.509 SubjectPublicKeyInfo prefix for secp256r1 (26 bytes, ends before the point). */
    private val P256_SPKI_PREFIX = hex(
        "3059301306072A8648CE3D020106082A8648CE3D030107034200",
    )

    private fun hex(text: String): ByteArray = ByteArray(text.length / 2) { i ->
        ((Character.digit(text[i * 2], 16) shl 4) or Character.digit(text[i * 2 + 1], 16)).toByte()
    }

    private val random = SecureRandom()

    /** Fresh ephemeral P-256 keypair; returns (private key, 65-byte uncompressed point). */
    fun generateKeyPair(): Pair<PrivateKey, ByteArray> {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"))
        val pair: KeyPair = generator.generateKeyPair()
        val spki = pair.public.encoded
        val point = spki.copyOfRange(spki.size - PUBLIC_POINT_SIZE, spki.size)
        return pair.private to point
    }

    /**
     * Validates the cmd 241 reply (field 1 = [ENCRYPT_ERROR_NONE], field 2 =
     * 65-byte uncompressed point) and derives the 16-byte AES-GCM session key.
     */
    fun deriveSessionKey(privateKey: PrivateKey, peerPoint: ByteArray): ByteArray {
        require(peerPoint.size == PUBLIC_POINT_SIZE && peerPoint[0] == UNCOMPRESSED_TAG) {
            "Invalid camera P-256 public key encoding"
        }
        val keyFactory = KeyFactory.getInstance("EC")
        val peerPublic = keyFactory.generatePublic(
            X509EncodedKeySpec(P256_SPKI_PREFIX + peerPoint),
        ) as ECPublicKey
        val agreement = javax.crypto.KeyAgreement.getInstance("ECDH")
        agreement.init(privateKey)
        agreement.doPhase(peerPublic, true)
        val secret = agreement.generateSecret()
        // Java may strip leading zeros from the shared x coordinate; HKDF needs
        // the fixed-width 32-byte field, so left-pad.
        val shared = ByteArray(SHARED_SECRET_SIZE)
        secret.copyInto(shared, SHARED_SECRET_SIZE - secret.size)
        return hkdfSha256(shared, HKDF_SALT, HKDF_INFO, SESSION_KEY_SIZE)
    }

    /** AES-128-GCM seal; returns ciphertext with the 16-byte tag appended. */
    fun seal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    /** AES-128-GCM open; [ciphertextAndTag] carries the tag appended. */
    fun open(key: ByteArray, nonce: ByteArray, ciphertextAndTag: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertextAndTag)
    }

    /**
     * [FrameSealer] bound to a session key. Wire order per the Python
     * reference (encode_frame): nonce(12) + TAG(16) + ciphertext — Java GCM
     * doFinal yields ciphertext+tag, so the tag must be moved to the front.
     */
    fun sealer(key: ByteArray): FrameSealer = FrameSealer { plaintext, aad ->
        val nonce = ByteArray(NONCE_SIZE).also { random.nextBytes(it) }
        val sealed = seal(key, nonce, plaintext, aad) // ciphertext + tag
        val tag = sealed.copyOfRange(sealed.size - TAG_SIZE, sealed.size)
        val ciphertext = sealed.copyOfRange(0, sealed.size - TAG_SIZE)
        nonce + tag + ciphertext
    }

    /** [FrameUnsealer] bound to a session key (wire: nonce, tag, ciphertext). */
    fun unsealer(key: ByteArray): FrameUnsealer = FrameUnsealer { nonce, ciphertextAndTag, aad ->
        open(key, nonce, ciphertextAndTag, aad)
    }

    /** RFC 5869 HKDF-SHA256 extract-and-expand. */
    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        val prk = run {
            mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(HASH_SIZE) else salt, "HmacSHA256"))
            mac.doFinal(ikm)
        }
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val output = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            mac.reset()
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            val take = minOf(previous.size, length - offset)
            previous.copyInto(output, offset, 0, take)
            offset += take
            counter++
        }
        return output
    }

    private const val PUBLIC_POINT_SIZE = 65
    private const val UNCOMPRESSED_TAG: Byte = 4
    private const val SHARED_SECRET_SIZE = 32
    private const val SESSION_KEY_SIZE = 16
    private const val TAG_BITS = 128
    private const val TAG_SIZE = 16
    private const val NONCE_SIZE = 12
    private const val HASH_SIZE = 32

    /** Exposed for tests: sealed output = nonce + tag + ciphertext, tag is [TAG_SIZE]. */
    const val SEALED_OVERHEAD = NONCE_SIZE + TAG_SIZE
}
