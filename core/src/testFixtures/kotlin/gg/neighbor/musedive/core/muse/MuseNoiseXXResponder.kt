// Portions translated from the Muse Gadget SDK (linux/src/musegadget/noise/, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

/** The server's side of the XX handshake, for tests only: it stands in for the Muse VM. */
class MuseNoiseXXResponder(private val keys: X25519KeySource = X25519KeySource.Random) {
    private val ss = MuseSymmetricState()
    private var e: X25519KeyPair? = null
    private var re: ByteArray? = null

    val handshakeHash: ByteArray get() = ss.h.copyOf()

    fun initialize(prologue: ByteArray = ByteArray(0)) = ss.initialize(prologue)

    /** Returns the initiator's payload. */
    fun readMessage1(msg1: ByteArray): ByteArray {
        if (msg1.size < 32) throw MuseNoiseException.Protocol("msg1 too short")
        val reBytes = msg1.copyOfRange(0, 32)
        re = reBytes
        ss.mixHash(reBytes)
        return ss.decryptAndHash(msg1.copyOfRange(32, msg1.size))
    }

    fun writeMessage2(payload: ByteArray = ByteArray(0)): ByteArray {
        val remote = re ?: throw MuseNoiseException.Protocol("wrong phase")
        val eKey = keys.next()
        e = eKey
        ss.mixHash(eKey.publicKey)
        ss.mixKey(NoiseConstants.dh(eKey, remote))
        val sKey = keys.next()
        val encS = ss.encryptAndHash(sKey.publicKey)
        ss.mixKey(NoiseConstants.dh(sKey, remote))
        return eKey.publicKey + encS + ss.encryptAndHash(payload)
    }

    /** Returns the initiator's payload. */
    fun readMessage3(msg3: ByteArray): ByteArray {
        if (msg3.size < NoiseConstants.MIN_MSG3_LEN) throw MuseNoiseException.Protocol("msg3 too short")
        val rs = ss.decryptAndHash(msg3.copyOfRange(0, 48))
        val eKey = e ?: throw MuseNoiseException.Protocol("missing responder ephemeral key")
        ss.mixKey(NoiseConstants.dh(eKey, rs))
        return ss.decryptAndHash(msg3.copyOfRange(48, msg3.size))
    }

    /** (send, receive) for the responder: the initiator's pair swapped. */
    fun split(): Pair<MuseCipherState, MuseCipherState> {
        val (c1, c2) = ss.split()
        return c2 to c1
    }
}
