// Portions translated from the Muse Gadget SDK (linux/src/musegadget/noise/ and link_client.py, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

/**
 * Streams over an established Noise session. Outbound frames are `ServiceRequest`s, inbound ones
 * `ServiceResponse`s; stream ids count up from 1. Any failure kills the transport, since a lost nonce cannot be
 * recovered. Not thread-safe: callers serialise encryption and sending (the order of frames is the nonce order).
 */
class MuseNoiseTransport(private val send: MuseCipherState, private val recv: MuseCipherState) {
    class Opened(val streamId: Long, val frames: List<ByteArray>)

    private val decoder = MuseNoiseFrameDecoder()
    private var nextStreamId = 1L
    private var dead = false

    fun encryptHttpRequest(
        method: String,
        path: String,
        body: ByteArray = ByteArray(0),
        service: MuseServiceType = MuseServiceType.DAEMON,
        headers: List<MuseHeader> = emptyList(),
    ): Opened = sendApplicationRequest(method, path, body, service, headers, endBody = true)

    fun startStreamRequest(
        method: String,
        path: String,
        service: MuseServiceType = MuseServiceType.DAEMON,
        headers: List<MuseHeader> = emptyList(),
    ): Opened = sendApplicationRequest(method, path, ByteArray(0), service, headers, endBody = false)

    fun encryptBodyChunk(
        streamId: Long,
        data: ByteArray,
        service: MuseServiceType = MuseServiceType.DAEMON,
        endBody: Boolean = false,
    ): List<ByteArray> = alive {
        encryptRequest(service, MuseServiceFrame(streamId, MuseServiceFrame.Payload.Body(MuseBodyChunk(data, endBody))))
    }

    fun encryptReset(
        streamId: Long,
        service: MuseServiceType = MuseServiceType.DAEMON,
        code: MuseResetCode = MuseResetCode.CANCELLED,
        reason: String = "",
    ): List<ByteArray> = alive {
        encryptRequest(service, MuseServiceFrame(streamId, MuseServiceFrame.Payload.Reset(MuseReset(code, reason))))
    }

    /** The frame once its last chunk has arrived, else null. The server never sends requests to a gadget. */
    fun decryptFrame(ciphertext: ByteArray): MuseServiceFrame? = alive {
        val plain = recv.decrypt(ByteArray(0), ciphertext)
        val whole = decoder.decode(plain) ?: return@alive null
        val response = MuseServiceResponse.decode(whole)
        if (response.payload.isEmpty()) throw MuseNoiseException.Protocol("empty ServiceResponse")
        val frame = MuseServiceFrame.decode(response.payload)
        if (frame.payload is MuseServiceFrame.Payload.Request) {
            throw MuseNoiseException.Protocol("unexpected request frame from server")
        }
        frame
    }

    private fun sendApplicationRequest(
        method: String,
        path: String,
        body: ByteArray,
        service: MuseServiceType,
        headers: List<MuseHeader>,
        endBody: Boolean,
    ): Opened = alive {
        val sid = nextStreamId++
        val request = MuseApplicationRequest(method, path, headers, body, endBody)
        Opened(sid, encryptRequest(service, MuseServiceFrame(sid, MuseServiceFrame.Payload.Request(request))))
    }

    private fun encryptRequest(service: MuseServiceType, frame: MuseServiceFrame): List<ByteArray> {
        val bytes = MuseServiceRequest(service, frame.encode()).encode()
        return MuseNoiseFrame.split(bytes).map { send.encrypt(ByteArray(0), it) }
    }

    private inline fun <T> alive(block: () -> T): T {
        if (dead) throw MuseNoiseException.Poisoned()
        return try {
            block()
        } catch (e: Exception) {
            dead = true
            throw e
        }
    }
}
