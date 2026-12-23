// Portions translated from the Muse Gadget SDK (linux/src/musegadget/noise/, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

/** Noise CipherState with AES-256-GCM. Any failure poisons it. */
class MuseCipherState {
    private var key: ByteArray? = null
    private var nonce = 0L
    private var poisoned = false

    val hasKey: Boolean get() = key != null

    fun initializeKey(raw: ByteArray) {
        if (poisoned) throw MuseNoiseException.Poisoned()
        if (raw.size != 32) throw MuseNoiseException.Protocol("AES-GCM key must be 32 bytes")
        key = raw.copyOf()
        nonce = 0
    }

    fun encrypt(ad: ByteArray, plaintext: ByteArray): ByteArray {
        if (poisoned) throw MuseNoiseException.Poisoned()
        val k = key ?: return plaintext
        val n = nextNonce()
        return try {
            MuseCrypto.aesGcmSeal(k, nonceIv(n), plaintext, ad)
        } catch (e: Exception) {
            poisoned = true
            throw MuseNoiseException.Protocol("encrypt failed")
        }
    }

    fun decrypt(ad: ByteArray, ciphertext: ByteArray): ByteArray {
        if (poisoned) throw MuseNoiseException.Poisoned()
        val k = key ?: return ciphertext
        if (ciphertext.size < NoiseConstants.AEAD_TAG_LEN) {
            poisoned = true
            throw MuseNoiseException.Protocol("ciphertext shorter than AEAD tag")
        }
        val n = nextNonce()
        return try {
            MuseCrypto.aesGcmOpen(k, nonceIv(n), ciphertext, ad)
        } catch (e: Exception) {
            poisoned = true
            throw MuseNoiseException.Protocol("decrypt failed")
        }
    }

    private fun nextNonce(): Long {
        if (nonce >= MAX_SAFE_NONCE) {
            poisoned = true
            throw MuseNoiseException.Protocol("nonce exhausted")
        }
        return nonce++
    }

    companion object {
        /** The SDK's Python implementation stops at 2^53 - 1, so this port does too. */
        const val MAX_SAFE_NONCE = (1L shl 53) - 1

        /** Noise's AESGCM nonce: four zero bytes, then the counter big-endian. */
        fun nonceIv(nonce: Long): ByteArray = ByteArray(12).also { iv ->
            for (i in 0 until 8) iv[4 + i] = (nonce ushr (56 - 8 * i)).toByte()
        }
    }
}

internal object NoiseConstants {
    val PROTOCOL_NAME = "Noise_XX_25519_AESGCM_SHA256".encodeToByteArray()
    const val DH_LEN = 32
    const val AEAD_TAG_LEN = 16
    const val MIN_MSG2_LEN = DH_LEN + (DH_LEN + AEAD_TAG_LEN) + AEAD_TAG_LEN
    const val MIN_MSG3_LEN = DH_LEN + AEAD_TAG_LEN + AEAD_TAG_LEN

    private val lowOrderPoints: List<ByteArray> = listOf(
        ByteArray(32),
        ByteArray(32).also { it[0] = 1 },
        hex("e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800"),
        hex("5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157"),
        ByteArray(32) { 0xFF.toByte() }.also { it[0] = 0xEC.toByte(); it[31] = 0x7F },
        ByteArray(32) { 0xFF.toByte() }.also { it[0] = 0xED.toByte(); it[31] = 0x7F },
        ByteArray(32) { 0xFF.toByte() }.also { it[0] = 0xEE.toByte(); it[31] = 0x7F },
    )

    fun hkdf2(chainingKey: ByteArray, ikm: ByteArray): Pair<ByteArray, ByteArray> {
        val temp = MuseCrypto.hmacSha256(chainingKey, ikm)
        val out1 = MuseCrypto.hmacSha256(temp, byteArrayOf(0x01))
        val out2 = MuseCrypto.hmacSha256(temp, out1 + byteArrayOf(0x02))
        return out1 to out2
    }

    fun dh(own: X25519KeyPair, peerPublic: ByteArray): ByteArray {
        if (peerPublic.size != DH_LEN) throw MuseNoiseException.Protocol("x25519 invalid public key length")
        if (lowOrderPoints.any { MuseCrypto.constantTimeEqual(it, peerPublic) }) {
            throw MuseNoiseException.Protocol("x25519 rejected low-order public key")
        }
        return own.agree(peerPublic) ?: throw MuseNoiseException.Protocol("x25519 DH produced all-zeros")
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}

/** Noise SymmetricState for `Noise_XX_25519_AESGCM_SHA256` (the name fits in 32 bytes, so it is zero-padded). */
internal class MuseSymmetricState {
    var ck = ByteArray(32)
        private set
    var h = ByteArray(32)
        private set
    private var cipher = MuseCipherState()

    fun initialize(prologue: ByteArray) {
        h = NoiseConstants.PROTOCOL_NAME.copyOf(32)
        ck = h.copyOf()
        mixHash(prologue)
    }

    fun mixHash(data: ByteArray) {
        h = MuseCrypto.sha256(h, data)
    }

    fun mixKey(ikm: ByteArray) {
        val (newCk, tempK) = NoiseConstants.hkdf2(ck, ikm)
        ck = newCk
        cipher = MuseCipherState().also { it.initializeKey(tempK) }
    }

    fun encryptAndHash(plaintext: ByteArray): ByteArray {
        val ct = cipher.encrypt(h, plaintext)
        mixHash(ct)
        return ct
    }

    fun decryptAndHash(ciphertext: ByteArray): ByteArray {
        val pt = cipher.decrypt(h, ciphertext)
        mixHash(ciphertext)
        return pt
    }

    /** The initiator's (send, receive) pair; the responder uses them the other way round. */
    fun split(): Pair<MuseCipherState, MuseCipherState> {
        val (k1, k2) = NoiseConstants.hkdf2(ck, ByteArray(0))
        ck = ByteArray(32)
        h = ByteArray(32)
        return MuseCipherState().also { it.initializeKey(k1) } to MuseCipherState().also { it.initializeKey(k2) }
    }
}
