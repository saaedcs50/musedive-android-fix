// Portions translated from the Muse Gadget SDK (linux/src/musegadget/noise/, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

/**
 * The gadget's side of `Noise_XX_25519_AESGCM_SHA256`: -> e; <- e, ee, s, es; -> s, se. The static key is made
 * fresh for every session, as the SDK's gadgets do. The Muse server sends no prologue and no payloads; both are
 * parameters so the published Noise test vectors can be replayed.
 */
class MuseNoiseXXInitiator(private val keys: X25519KeySource = X25519KeySource.Random) {
    private enum class Phase { CREATED, INITIALIZED, MSG1_SENT, MSG2_READ, MSG3_SENT, SPLIT, DEAD }

    private val ss = MuseSymmetricState()
    private var e: X25519KeyPair? = null
    private var re: ByteArray? = null
    private var phase = Phase.CREATED

    val handshakeHash: ByteArray get() = ss.h.copyOf()

    fun initialize(prologue: ByteArray = ByteArray(0)) {
        expectPhase(Phase.CREATED)
        ss.initialize(prologue)
        phase = Phase.INITIALIZED
    }

    fun writeMessage1(payload: ByteArray = ByteArray(0)): ByteArray {
        expectPhase(Phase.INITIALIZED)
        return guarded {
            val key = keys.next()
            e = key
            ss.mixHash(key.publicKey)
            val body = ss.encryptAndHash(payload)
            phase = Phase.MSG1_SENT
            key.publicKey + body
        }
    }

    /** Returns the responder's payload. */
    fun readMessage2(msg: ByteArray): ByteArray {
        expectPhase(Phase.MSG1_SENT)
        if (msg.size < NoiseConstants.MIN_MSG2_LEN) {
            phase = Phase.DEAD
            throw MuseNoiseException.Protocol("message 2 too short (${msg.size})")
        }
        return guarded {
            val ephemeral = e ?: throw MuseNoiseException.Protocol("missing ephemeral key")
            val reBytes = msg.copyOfRange(0, 32)
            re = reBytes
            ss.mixHash(reBytes)
            ss.mixKey(NoiseConstants.dh(ephemeral, reBytes))
            val rsEnd = 32 + 32 + 16
            val rs = ss.decryptAndHash(msg.copyOfRange(32, rsEnd))
            ss.mixKey(NoiseConstants.dh(ephemeral, rs))
            val payload = ss.decryptAndHash(msg.copyOfRange(rsEnd, msg.size))
            phase = Phase.MSG2_READ
            payload
        }
    }

    fun writeMessage3(payload: ByteArray = ByteArray(0)): ByteArray {
        expectPhase(Phase.MSG2_READ)
        return guarded {
            val s = keys.next()
            val encS = ss.encryptAndHash(s.publicKey)
            val remote = re ?: throw MuseNoiseException.Protocol("missing remote ephemeral key")
            ss.mixKey(NoiseConstants.dh(s, remote))
            val encPayload = ss.encryptAndHash(payload)
            phase = Phase.MSG3_SENT
            encS + encPayload
        }
    }

    /** (send, receive) cipher states for the transport. */
    fun split(): Pair<MuseCipherState, MuseCipherState> {
        expectPhase(Phase.MSG3_SENT)
        phase = Phase.SPLIT
        e = null
        re = null
        return ss.split()
    }

    private fun expectPhase(wanted: Phase) {
        if (phase != wanted) throw MuseNoiseException.Protocol("wrong phase")
    }

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (err: Exception) {
        phase = Phase.DEAD
        throw err
    }
}
