// Portions translated from the Muse Gadget SDK (linux/src/musegadget/noise/ and link_client.py, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import gg.neighbor.musedive.core.muse.MuseProto.WIRE_DELIMITED
import gg.neighbor.musedive.core.muse.MuseProto.WIRE_VARINT

enum class MuseServiceType(val raw: Long) {
    DAEMON(0), SENTINEL(1), VAULT(2), AUTHD(3), GADGET(6);

    companion object {
        fun of(raw: Long): MuseServiceType? = entries.firstOrNull { it.raw == raw }
    }
}

enum class MuseResetCode(val raw: Int) {
    UNSPECIFIED(0), CANCELLED(1), TIMEOUT(2), PROTOCOL_ERROR(3), REFUSED_STREAM(4), INTERNAL_ERROR(5),
    SERVICE_UNAVAILABLE(6);

    companion object {
        fun of(raw: Int): MuseResetCode? = entries.firstOrNull { it.raw == raw }
    }
}

data class MuseHeader(val key: String, val value: String) {
    fun encode(): ByteArray = ProtoWriter().apply {
        if (key.isNotEmpty()) string(1, key)
        if (value.isNotEmpty()) string(2, value)
    }.bytes()

    companion object {
        fun decode(data: ByteArray): MuseHeader {
            var key = ""
            var value = ""
            val r = ProtoReader(data)
            while (r.hasMore) {
                val (f, w) = r.readKey()
                when (f) {
                    1 -> { r.expect(w, WIRE_DELIMITED, "Header.key"); key = r.readString() }
                    2 -> { r.expect(w, WIRE_DELIMITED, "Header.value"); value = r.readString() }
                    else -> r.skip(w)
                }
            }
            return MuseHeader(key, value)
        }
    }
}

class MuseApplicationRequest(
    val verb: String,
    val path: String,
    val headers: List<MuseHeader> = emptyList(),
    val body: ByteArray = ByteArray(0),
    val endBody: Boolean = false,
) {
    fun encode(): ByteArray = ProtoWriter().apply {
        if (verb.isNotEmpty()) string(1, verb)
        if (path.isNotEmpty()) string(2, path)
        headers.forEach { delimited(3, it.encode()) }
        if (body.isNotEmpty()) delimited(4, body)
        if (endBody) bool(5, true)
    }.bytes()

    companion object {
        fun decode(data: ByteArray): MuseApplicationRequest {
            var verb = ""
            var path = ""
            val headers = mutableListOf<MuseHeader>()
            var body = ByteArray(0)
            var endBody = false
            val r = ProtoReader(data)
            while (r.hasMore) {
                val (f, w) = r.readKey()
                when (f) {
                    1 -> { r.expect(w, WIRE_DELIMITED, "Req.verb"); verb = r.readString() }
                    2 -> { r.expect(w, WIRE_DELIMITED, "Req.path"); path = r.readString() }
                    3 -> { r.expect(w, WIRE_DELIMITED, "Req.headers"); headers += MuseHeader.decode(r.readDelimited()) }
                    4 -> { r.expect(w, WIRE_DELIMITED, "Req.body"); body = r.readDelimited() }
                    5 -> { r.expect(w, WIRE_VARINT, "Req.end_body"); endBody = r.readBool() }
                    else -> r.skip(w)
                }
            }
            return MuseApplicationRequest(verb, path, headers, body, endBody)
        }
    }
}

class MuseApplicationResponse(
    val status: Int,
    val headers: List<MuseHeader> = emptyList(),
    val body: ByteArray = ByteArray(0),
    val endBody: Boolean = false,
) {
    fun encode(): ByteArray = ProtoWriter().apply {
        if (status != 0) int32(1, status)
        headers.forEach { delimited(2, it.encode()) }
        if (body.isNotEmpty()) delimited(3, body)
        if (endBody) bool(4, true)
    }.bytes()

    companion object {
        fun decode(data: ByteArray): MuseApplicationResponse {
            var status = 0
            val headers = mutableListOf<MuseHeader>()
            var body = ByteArray(0)
            var endBody = false
            val r = ProtoReader(data)
            while (r.hasMore) {
                val (f, w) = r.readKey()
                when (f) {
                    1 -> { r.expect(w, WIRE_VARINT, "Resp.status"); status = r.readInt32("Resp.status") }
                    2 -> { r.expect(w, WIRE_DELIMITED, "Resp.headers"); headers += MuseHeader.decode(r.readDelimited()) }
                    3 -> { r.expect(w, WIRE_DELIMITED, "Resp.body"); body = r.readDelimited() }
                    4 -> { r.expect(w, WIRE_VARINT, "Resp.end_body"); endBody = r.readBool() }
                    else -> r.skip(w)
                }
            }
            return MuseApplicationResponse(status, headers, body, endBody)
        }
    }
}

class MuseBodyChunk(val data: ByteArray, val endBody: Boolean) {
    fun encode(): ByteArray = ProtoWriter().apply {
        if (data.isNotEmpty()) delimited(1, data)
        if (endBody) bool(2, true)
    }.bytes()

    companion object {
        fun decode(data: ByteArray): MuseBodyChunk {
            var chunk = ByteArray(0)
            var endBody = false
            val r = ProtoReader(data)
            while (r.hasMore) {
                val (f, w) = r.readKey()
                when (f) {
                    1 -> { r.expect(w, WIRE_DELIMITED, "BodyChunk.data"); chunk = r.readDelimited() }
                    2 -> { r.expect(w, WIRE_VARINT, "BodyChunk.end_body"); endBody = r.readBool() }
                    else -> r.skip(w)
                }
            }
            return MuseBodyChunk(chunk, endBody)
        }
    }
}

data class MuseReset(val code: MuseResetCode, val reason: String) {
    fun encode(): ByteArray = ProtoWriter().apply {
        if (code != MuseResetCode.UNSPECIFIED) int32(1, code.raw)
        if (reason.isNotEmpty()) string(2, reason)
    }.bytes()

    companion object {
        fun decode(data: ByteArray): MuseReset {
            var code = MuseResetCode.UNSPECIFIED
            var reason = ""
            val r = ProtoReader(data)
            while (r.hasMore) {
                val (f, w) = r.readKey()
                when (f) {
                    1 -> {
                        r.expect(w, WIRE_VARINT, "Reset.code")
                        code = MuseResetCode.of(r.readInt32("Reset.code")) ?: throw MuseNoiseException.Proto("Reset.code unknown")
                    }
                    2 -> { r.expect(w, WIRE_DELIMITED, "Reset.reason"); reason = r.readString() }
                    else -> r.skip(w)
                }
            }
            return MuseReset(code, reason)
        }
    }
}

/** One frame of a stream: exactly one of request, response, body chunk or reset (or none). */
class MuseServiceFrame(val streamId: Long, val payload: Payload?) {
    sealed class Payload {
        class Request(val request: MuseApplicationRequest) : Payload()
        class Response(val response: MuseApplicationResponse) : Payload()
        class Body(val chunk: MuseBodyChunk) : Payload()
        class Reset(val reset: MuseReset) : Payload()
    }

    fun encode(): ByteArray = ProtoWriter().apply {
        if (streamId != 0L) varint(1, streamId)
        when (payload) {
            is Payload.Request -> delimited(2, payload.request.encode())
            is Payload.Response -> delimited(3, payload.response.encode())
            is Payload.Body -> delimited(4, payload.chunk.encode())
            is Payload.Reset -> delimited(5, payload.reset.encode())
            null -> Unit
        }
    }.bytes()

    companion object {
        fun decode(data: ByteArray): MuseServiceFrame {
            var streamId = 0L
            var payload: Payload? = null
            val r = ProtoReader(data)
            while (r.hasMore) {
                val (f, w) = r.readKey()
                when (f) {
                    1 -> { r.expect(w, WIRE_VARINT, "Frame.stream_id"); streamId = r.readVarint() }
                    2 -> { r.expect(w, WIRE_DELIMITED, "Frame.request"); payload = Payload.Request(MuseApplicationRequest.decode(r.readDelimited())) }
                    3 -> { r.expect(w, WIRE_DELIMITED, "Frame.response"); payload = Payload.Response(MuseApplicationResponse.decode(r.readDelimited())) }
                    4 -> { r.expect(w, WIRE_DELIMITED, "Frame.body_chunk"); payload = Payload.Body(MuseBodyChunk.decode(r.readDelimited())) }
                    5 -> { r.expect(w, WIRE_DELIMITED, "Frame.reset"); payload = Payload.Reset(MuseReset.decode(r.readDelimited())) }
                    else -> r.skip(w)
                }
            }
            return MuseServiceFrame(streamId, payload)
        }
    }
}

class MuseServiceRequest(val service: MuseServiceType, val payload: ByteArray) {
    fun encode(): ByteArray = ProtoWriter().apply {
        if (service != MuseServiceType.DAEMON) varint(1, service.raw)
        if (payload.isNotEmpty()) delimited(2, payload)
    }.bytes()

    companion object {
        fun decode(data: ByteArray): MuseServiceRequest {
            var service = MuseServiceType.DAEMON
            var payload = ByteArray(0)
            val r = ProtoReader(data)
            while (r.hasMore) {
                val (f, w) = r.readKey()
                when (f) {
                    1 -> {
                        r.expect(w, WIRE_VARINT, "SvcReq.service")
                        val raw = r.readVarint()
                        service = MuseServiceType.of(raw) ?: throw MuseNoiseException.Proto("unknown service $raw")
                    }
                    2 -> { r.expect(w, WIRE_DELIMITED, "SvcReq.payload"); payload = r.readDelimited() }
                    else -> r.skip(w)
                }
            }
            return MuseServiceRequest(service, payload)
        }
    }
}

class MuseServiceResponse(val payload: ByteArray) {
    fun encode(): ByteArray = if (payload.isEmpty()) ByteArray(0) else ProtoWriter().delimited(1, payload).bytes()

    companion object {
        fun decode(data: ByteArray): MuseServiceResponse {
            var payload = ByteArray(0)
            val r = ProtoReader(data)
            while (r.hasMore) {
                val (f, w) = r.readKey()
                when (f) {
                    1 -> { r.expect(w, WIRE_DELIMITED, "SvcResp.payload"); payload = r.readDelimited() }
                    else -> r.skip(w)
                }
            }
            return MuseServiceResponse(payload)
        }
    }
}
