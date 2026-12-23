// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The `Noise_XX_25519_AESGCM_SHA256` entry of cacophony's published test vectors
 * (github.com/haskell-cryptography/cacophony, vectors/cacophony.txt, public domain): fixed keys, a prologue and
 * payloads in every message, then three transport messages.
 */
class NoiseVectorTest {
    private val prologue = hex("4a6f686e2047616c74")
    private val initStatic = hex("e61ef9919cde45dd5f82166404bd08e38bceb5dfdfded0a34c8df7ed542214d1")
    private val initEphemeral = hex("893e28b9dc6ca8d611ab664754b8ceb7bac5117349a4439a6b0569da977c464a")
    private val respStatic = hex("4a3acbfdb163dec651dfa3194dece676d437029c62a408b4c5ea9114246e4893")
    private val respEphemeral = hex("bbdb4cdbd309f1a1f2e1456967fe288cadd6f712d65dc7b7793d5e63da6b375b")
    private val handshakeHash = "1b7aefb1125762aa21a252890d00af54519638b76437444538f9a52f21e2e0dc"
    private val messages = listOf(
        "4c756477696720766f6e204d69736573" to
            "ca35def5ae56cec33dc2036731ab14896bc4c75dbb07a61f879f8e3afa4c79444c756477696720766f6e204d69736573",
        "4d757272617920526f746862617264" to
            "95ebc60d2b1fa672c1f46a8aa265ef51bfe38e7ccb39ec5be34069f144808843757117acceb05bd7a45733bc22015c97a9d0cbaf41b80446d5988ff5127235d76b79eade70f473d6a4ef521fdcbeda5340d01e028ba793fc059f2724a83af05f12dda0448a7621a926b379a92477fd",
        "462e20412e20486179656b" to
            "c90f1cf77eba4e50edb038991565e36c9758943a989229b6051244dc4fbecb6946744b401af2ee1a5881b65fbb87fd07cb6a328ececc9ce6ce84c399dc332d4fd521fa4bb7f467ce909395",
        "4361726c204d656e676572" to "bc3fa77f6aca3e8466d7dc6bea10013e88a6a29add5132b461806c",
        "4a65616e2d426170746973746520536179" to "250b01074cdfe0df2ecf8ccbf1737b15a2ddb5b52fd9a396604e9c793cee3b3bb9",
        "457567656e2042f6686d20766f6e2042617765726b" to
            "449d4d433b3cdc3d02bf6fc881774b9df54366ebcffb9689bb13f14709822cd7ef42bcdb4d",
    )

    @Test
    fun initiatorReproducesThePublishedHandshakeAndTransport() {
        val initiator = MuseNoiseXXInitiator(X25519KeySource.fixed(initEphemeral, initStatic))
        val responder = MuseNoiseXXResponder(X25519KeySource.fixed(respEphemeral, respStatic))
        initiator.initialize(prologue)
        responder.initialize(prologue)

        val msg1 = initiator.writeMessage1(hex(messages[0].first))
        assertEquals(messages[0].second, msg1.toHex())
        assertEquals(messages[0].first, responder.readMessage1(msg1).toHex())

        val msg2 = responder.writeMessage2(hex(messages[1].first))
        assertEquals(messages[1].second, msg2.toHex())
        assertEquals(messages[1].first, initiator.readMessage2(msg2).toHex())

        val msg3 = initiator.writeMessage3(hex(messages[2].first))
        assertEquals(messages[2].second, msg3.toHex())
        assertEquals(messages[2].first, responder.readMessage3(msg3).toHex())

        assertEquals(handshakeHash, initiator.handshakeHash.toHex())
        assertEquals(handshakeHash, responder.handshakeHash.toHex())

        val (iSend, iRecv) = initiator.split()
        val (rSend, _) = responder.split()
        assertEquals(messages[3].second, rSend.encrypt(ByteArray(0), hex(messages[3].first)).toHex())
        assertEquals(messages[3].first, iRecv.decrypt(ByteArray(0), hex(messages[3].second)).toHex())
        assertEquals(messages[4].second, iSend.encrypt(ByteArray(0), hex(messages[4].first)).toHex())
        assertEquals(messages[5].first, iRecv.decrypt(ByteArray(0), hex(messages[5].second)).toHex())
    }
}
