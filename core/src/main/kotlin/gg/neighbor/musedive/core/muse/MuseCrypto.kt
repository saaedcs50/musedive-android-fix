// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.math.ec.rfc7748.X25519

/**
 * The primitives the Muse protocol needs, in one place. SHA-256, HMAC, AES-GCM and P-256 ECDH use the platform's
 * JCA providers (Conscrypt on Android). X25519 uses Bouncy Castle because JCA X25519 is missing on older Android releases,
 * and one code path keeps JVM tests and phones identical. Bouncy Castle also does the P-256 point checks, which
 * JCA providers do not all perform.
 */
object MuseCrypto {
    private val random = SecureRandom()

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also { random.nextBytes(it) }

    fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        parts.forEach { digest.update(it) }
        return digest.digest()
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        // JCA refuses an empty key; HMAC pads keys with zeros, so one zero byte is the same key.
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(if (key.isEmpty()) ByteArray(1) else key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** RFC 5869 extract-then-expand. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray =
        hkdfExpand(hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, ikm), info, length)

    fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..255 * 32)
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var written = 0
        var counter = 1
        while (written < length) {
            previous = hmacSha256(prk, previous + info + byteArrayOf(counter.toByte()))
            val take = minOf(previous.size, length - written)
            previous.copyInto(out, written, 0, take)
            written += take
            counter++
        }
        return out
    }

    /** Returns ciphertext followed by the 16-byte tag. */
    fun aesGcmSeal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray =
        gcm(Cipher.ENCRYPT_MODE, key, nonce, aad).doFinal(plaintext)

    /** Takes ciphertext followed by the 16-byte tag; throws when authentication fails. */
    fun aesGcmOpen(key: ByteArray, nonce: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray =
        gcm(Cipher.DECRYPT_MODE, key, nonce, aad).doFinal(sealed)

    private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray): Cipher {
        require(key.size == 32 && nonce.size == 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher
    }

    fun constantTimeEqual(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)
}

/** An X25519 key pair as raw 32-byte strings. */
class X25519KeyPair(val privateKey: ByteArray) {
    val publicKey: ByteArray = ByteArray(32).also { X25519.scalarMultBase(privateKey, 0, it, 0) }

    /** Raw shared secret; null when the result is all zeros (a low-order peer key). */
    fun agree(peerPublic: ByteArray): ByteArray? {
        val out = ByteArray(32)
        return if (X25519.calculateAgreement(privateKey, 0, peerPublic, 0, out, 0)) out else null
    }

    companion object {
        fun generate(): X25519KeyPair = X25519KeyPair(ByteArray(32).also { X25519.generatePrivateKey(SecureRandom(), it) })
    }
}

/** Where the Noise handshake gets its X25519 keys; tests hand out fixed keys to replay published vectors. */
fun interface X25519KeySource {
    fun next(): X25519KeyPair

    companion object {
        val Random = X25519KeySource { X25519KeyPair.generate() }

        fun fixed(vararg privateKeys: ByteArray): X25519KeySource {
            val queue = ArrayDeque(privateKeys.map { X25519KeyPair(it) })
            return X25519KeySource { queue.removeFirst() }
        }
    }
}

/** A P-256 key pair for BLE pairing; the public key is the 65-byte uncompressed point (x9.63). */
class P256KeyPair private constructor(private val privateKey: ECPrivateKey, val publicKey: ByteArray) {
    /** ECDH x-coordinate (32 bytes); throws [IllegalArgumentException] for a point that is not on the curve. */
    fun agree(peerPublic: ByteArray): ByteArray {
        val point = validatedPoint(peerPublic)
        val peer = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, params))
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(privateKey)
        agreement.doPhase(peer, true)
        return agreement.generateSecret()
    }

    companion object {
        private val curve = CustomNamedCurves.getByName("secp256r1")
        private val params: ECParameterSpec by lazy {
            (generator().generateKeyPair().public as ECPublicKey).params
        }

        private fun generator() = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }

        fun generate(): P256KeyPair {
            val pair = generator().generateKeyPair()
            val pub = pair.public as ECPublicKey
            return P256KeyPair(pair.private as ECPrivateKey, encodePoint(pub.w.affineX, pub.w.affineY))
        }

        /** A fixed key from its 32-byte scalar, as the SDK's test vectors give it. */
        fun fromPrivateScalar(raw: ByteArray): P256KeyPair {
            require(raw.size == 32)
            val d = BigInteger(1, raw)
            val q = curve.g.multiply(d).normalize()
            val priv = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(d, params)) as ECPrivateKey
            return P256KeyPair(priv, q.getEncoded(false))
        }

        fun validatedPoint(encoded: ByteArray): ECPoint {
            require(encoded.size == 65 && encoded[0] == 0x04.toByte()) { "not an uncompressed P-256 point" }
            val point = curve.curve.decodePoint(encoded)
            require(point.isValid && !point.isInfinity) { "point not on P-256" }
            val n = point.normalize()
            return ECPoint(n.affineXCoord.toBigInteger(), n.affineYCoord.toBigInteger())
        }

        private fun encodePoint(x: BigInteger, y: BigInteger): ByteArray =
            byteArrayOf(0x04) + fixed32(x) + fixed32(y)

        private fun fixed32(v: BigInteger): ByteArray {
            val raw = v.toByteArray()
            return when {
                raw.size == 32 -> raw
                raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size)
                else -> ByteArray(32 - raw.size) + raw
            }
        }
    }
}
