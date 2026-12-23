// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Published vectors for the primitives, so the port is checked against more than itself. */
class MuseCryptoTest {
    @Test
    fun x25519Rfc7748Section5_2() {
        val k = hex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4")
        val u = hex("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c")
        assertEquals("c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552", X25519KeyPair(k).agree(u)!!.toHex())
    }

    @Test
    fun x25519Rfc7748Section6_1() {
        val alice = X25519KeyPair(hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a"))
        val bob = X25519KeyPair(hex("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb"))
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", alice.publicKey.toHex())
        assertEquals("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", bob.publicKey.toHex())
        val shared = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"
        assertEquals(shared, alice.agree(bob.publicKey)!!.toHex())
        assertEquals(shared, bob.agree(alice.publicKey)!!.toHex())
    }

    @Test
    fun lowOrderPeerKeysAreRejected() {
        val own = X25519KeyPair.generate()
        assertNull(own.agree(ByteArray(32)), "an all-zero result is refused")
        assertFailsWith<MuseNoiseException.Protocol> { NoiseConstants.dh(own, ByteArray(32).also { it[0] = 1 }) }
        assertFailsWith<MuseNoiseException.Protocol> { NoiseConstants.dh(own, ByteArray(31)) }
    }

    @Test
    fun aes256GcmNistTestCases13And14() {
        assertEquals("530f8afbc74536b9a963b4f1c4cb738b", MuseCrypto.aesGcmSeal(ByteArray(32), ByteArray(12), ByteArray(0), ByteArray(0)).toHex())
        val sealed = MuseCrypto.aesGcmSeal(ByteArray(32), ByteArray(12), ByteArray(16), ByteArray(0))
        assertEquals("cea7403d4d606b6e074ec5d3baf39d18" + "d0d1c8a799996bf0265b98b5d48ab919", sealed.toHex())
        assertContentEquals(ByteArray(16), MuseCrypto.aesGcmOpen(ByteArray(32), ByteArray(12), sealed, ByteArray(0)))
        sealed[0] = (sealed[0] + 1).toByte()
        assertFailsWith<Exception> { MuseCrypto.aesGcmOpen(ByteArray(32), ByteArray(12), sealed, ByteArray(0)) }
    }

    @Test
    fun hkdfRfc5869TestCase1() {
        val okm = MuseCrypto.hkdf(
            ikm = ByteArray(22) { 0x0b },
            salt = hex("000102030405060708090a0b0c"),
            info = hex("f0f1f2f3f4f5f6f7f8f9"),
            length = 42,
        )
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", okm.toHex())
    }

    @Test
    fun cipherStateNonceLayoutAndPoisoning() {
        assertEquals("000000000000000000000102", MuseCipherState.nonceIv(0x0102).toHex())
        val a = MuseCipherState().also { it.initializeKey(ByteArray(32)) }
        val b = MuseCipherState().also { it.initializeKey(ByteArray(32)) }
        val first = a.encrypt(ByteArray(0), "x".encodeToByteArray())
        val second = a.encrypt(ByteArray(0), "x".encodeToByteArray())
        assertContentEquals("x".encodeToByteArray(), b.decrypt(ByteArray(0), first))
        assertFailsWith<MuseNoiseException.Protocol> { b.decrypt(ByteArray(0), first) }
        assertFailsWith<MuseNoiseException.Poisoned> { b.decrypt(ByteArray(0), second) }
        assertFailsWith<MuseNoiseException.Protocol> { MuseCipherState().initializeKey(ByteArray(16)) }
        val plain = MuseCipherState()
        assertContentEquals(byteArrayOf(1, 2), plain.encrypt(ByteArray(0), byteArrayOf(1, 2)), "no key: no encryption")
    }
}
