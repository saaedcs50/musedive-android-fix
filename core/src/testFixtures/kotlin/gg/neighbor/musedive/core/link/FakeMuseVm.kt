// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.MuseApplicationRequest
import gg.neighbor.musedive.core.muse.MuseApplicationResponse
import gg.neighbor.musedive.core.muse.MuseBodyChunk
import gg.neighbor.musedive.core.muse.MuseCipherState
import gg.neighbor.musedive.core.muse.MuseControlDecoder
import gg.neighbor.musedive.core.muse.MuseControlFraming
import gg.neighbor.musedive.core.muse.MuseNoiseFrame
import gg.neighbor.musedive.core.muse.MuseNoiseFrameDecoder
import gg.neighbor.musedive.core.muse.MuseNoiseXXResponder
import gg.neighbor.musedive.core.muse.MuseServiceFrame
import gg.neighbor.musedive.core.muse.MuseServiceFrame.Payload
import gg.neighbor.musedive.core.muse.MuseServiceRequest
import gg.neighbor.musedive.core.muse.MuseServiceResponse
import gg.neighbor.musedive.core.muse.MuseServiceType
import gg.neighbor.musedive.core.muse.string
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The Muse VM end of one gadget link: it completes the Noise handshake, reads what the gadget sends, and lets a
 * test answer with control messages or raw frames. In memory, [socket] is the gadget's end; behind the host
 * server ([FakeMuseServer][gg.neighbor.musedive.core.fake.FakeMuseServer]) a WebSocket feeds [receiveFromGadget].
 */
class FakeMuseVm private constructor(
    scope: CoroutineScope,
    private val behaviour: Behaviour,
    private val upgradeStatus: Int?,
    private val toGadgetWire: (suspend (ByteArray) -> Unit)?,
    private val closeWire: (abrupt: Boolean) -> Unit,
) {
    /** How much this VM does on its own. Low-level tests answer everything themselves (the defaults). */
    data class Behaviour(
        val answerHandshake: Boolean = true,
        val ackRegister: Boolean = false,
        val answerUploads: Boolean = false,
    )

    class StreamRequest(val streamId: Long, val service: MuseServiceType, val request: MuseApplicationRequest)

    class Upload(val path: String, val bytes: ByteArray)

    constructor(scope: CoroutineScope, upgradeStatus: Int? = null, behaviour: Behaviour = Behaviour()) :
        this(scope, behaviour, upgradeStatus, null, {})

    private val toVm = Channel<ByteArray>(Channel.UNLIMITED)
    private val toGadget = Channel<ByteArray>(Channel.UNLIMITED)
    private val sendLock = Mutex()
    private lateinit var send: MuseCipherState
    private lateinit var recv: MuseCipherState
    private val frameDecoder = MuseNoiseFrameDecoder()
    private val controlDecoder = MuseControlDecoder()
    private var controlStream = 0L
    private var controlAnswered = false
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val nextInvoke = AtomicInteger()

    /** Control messages from the gadget, in order (results included). */
    val control = Channel<JsonObject>(Channel.UNLIMITED)
    /** Requests on other streams (uploads, chat). */
    val requests = Channel<StreamRequest>(Channel.UNLIMITED)
    /** Resets the gadget sent, by stream id. */
    val resets = Channel<Long>(Channel.UNLIMITED)
    /** The `link.register` params, once they arrive. */
    val registered = CompletableDeferred<JsonObject>()
    /** Completes when the gadget's end of the link is gone. */
    val gone = CompletableDeferred<Unit>()
    /** Files the gadget uploaded, when [Behaviour.answerUploads] is on. */
    val uploads = CopyOnWriteArrayList<Upload>()

    val socket = object : LinkSocket {
        override suspend fun send(bytes: ByteArray) = try {
            toVm.send(bytes)
        } catch (e: ClosedSendChannelException) {
            throw LinkClosedException("closed")
        }

        override suspend fun receive(): ByteArray = try {
            toGadget.receive()
        } catch (e: ClosedReceiveChannelException) {
            throw LinkClosedException("closed", upgradeStatus)
        }

        override fun close() {
            toGadget.close()
            toVm.close()
        }
    }

    init {
        if (upgradeStatus != null) {
            toGadget.close()
            gone.complete(Unit)
        } else {
            scope.launch { serve() }
        }
    }

    /** Bytes the gadget sent over the wire (host server only). */
    fun receiveFromGadget(bytes: ByteArray) {
        toVm.trySend(bytes)
    }

    /** The wire closed from the gadget's side (host server only). */
    fun gadgetClosed() {
        toVm.close()
    }

    private suspend fun toGadget(bytes: ByteArray) {
        val wire = toGadgetWire
        if (wire != null) wire(bytes) else toGadget.trySend(bytes)
    }

    private suspend fun serve() {
        try {
            val responder = MuseNoiseXXResponder()
            responder.initialize()
            responder.readMessage1(toVm.receive())
            if (!behaviour.answerHandshake) {
                for (ignored in toVm) Unit
                return
            }
            toGadget(responder.writeMessage2())
            responder.readMessage3(toVm.receive())
            val (s, r) = responder.split()
            send = s
            recv = r
            for (wire in toVm) {
                val whole = frameDecoder.decode(recv.decrypt(ByteArray(0), wire)) ?: continue
                val svc = MuseServiceRequest.decode(whole)
                handle(svc.service, MuseServiceFrame.decode(svc.payload))
            }
        } catch (e: ClosedReceiveChannelException) {
            // The gadget hung up during the handshake.
        } finally {
            gone.complete(Unit)
            waiting.values.forEach { it.cancel() }
        }
    }

    private suspend fun handle(service: MuseServiceType, frame: MuseServiceFrame) {
        when (val p = frame.payload) {
            is Payload.Request -> if (p.request.path == "/api/gadget/control") {
                controlStream = frame.streamId
            } else {
                requests.send(StreamRequest(frame.streamId, service, p.request))
                if (behaviour.answerUploads && p.request.path == "/fs/upload") answerUpload(frame.streamId, p.request)
            }
            is Payload.Body -> if (frame.streamId == controlStream) controlDecoder.feed(p.chunk.data).forEach { fromGadget(it) }
            is Payload.Reset -> resets.send(frame.streamId)
            else -> Unit
        }
    }

    private suspend fun fromGadget(message: JsonObject) {
        control.send(message)
        when (message.string("method")) {
            "link.register" -> {
                (message["params"] as? JsonObject)?.let { registered.complete(it) }
                if (behaviour.ackRegister) {
                    sendControl(buildJsonObject {
                        put("type", JsonPrimitive("res"))
                        put("id", message["id"] ?: JsonPrimitive(""))
                        put("ok", JsonPrimitive(true))
                    })
                }
            }
            "link.result" -> message.string("id")?.let { waiting.remove(it)?.complete(message) }
        }
    }

    private suspend fun answerUpload(streamId: Long, request: MuseApplicationRequest) {
        val type = request.headers.firstOrNull { it.key.equals("content-type", ignoreCase = true) }?.value.orEmpty()
        MultipartUpload.parse(type, request.body)?.let { uploads += Upload(it.first, it.second) }
        sendFrame(MuseServiceFrame(streamId, Payload.Response(MuseApplicationResponse(201, endBody = true))))
    }

    /** Sends `link.invoke` and waits for its `link.result`; null when the link ends first. */
    suspend fun invoke(command: String, params: JsonObject = JsonObject(emptyMap()), id: String = newInvokeId()): JsonObject? {
        val reply = expectResult(id)
        sendControl(invokeMessage(id, command, params))
        return try {
            reply.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (gone.isCompleted) null else throw e
        }
    }

    /** Several invokes in one body chunk, as Muse may batch them; the results in the order of [calls]. */
    suspend fun invokeAll(calls: List<Pair<String, JsonObject>>): List<JsonObject?> {
        val ids = calls.map { newInvokeId() }
        val replies = ids.map { expectResult(it) }
        val framed = calls.zip(ids).fold(ByteArray(0)) { acc, (call, id) ->
            acc + MuseControlFraming.encode(invokeMessage(id, call.first, call.second))
        }
        sendControlBytes(framed)
        return replies.map { runCatching { it.await() }.getOrNull() }
    }

    fun newInvokeId(): String = "inv-${nextInvoke.incrementAndGet()}"

    fun expectResult(id: String): CompletableDeferred<JsonObject> =
        CompletableDeferred<JsonObject>().also { waiting[id] = it }

    /** One control message to the gadget: the first one opens the response, later ones are body chunks. */
    suspend fun sendControl(message: JsonObject) = sendControlBytes(MuseControlFraming.encode(message))

    private suspend fun sendControlBytes(bytes: ByteArray) {
        val opening = sendLock.withLock { (!controlAnswered).also { controlAnswered = true } }
        val payload = if (opening) {
            Payload.Response(MuseApplicationResponse(200, body = bytes))
        } else {
            Payload.Body(MuseBodyChunk(bytes, false))
        }
        sendFrame(MuseServiceFrame(controlStream, payload))
    }

    suspend fun sendFrame(frame: MuseServiceFrame) = sendLock.withLock {
        MuseNoiseFrame.split(MuseServiceResponse(frame.encode()).encode()).forEach { toGadget(send.encrypt(ByteArray(0), it)) }
    }

    /** Two frames whose Noise chunks arrive alternately, as a busy VM may send them. */
    suspend fun sendInterleaved(first: MuseServiceFrame, second: MuseServiceFrame) = sendLock.withLock {
        val a = MuseNoiseFrame.split(MuseServiceResponse(first.encode()).encode())
        val b = MuseNoiseFrame.split(MuseServiceResponse(second.encode()).encode())
        for (i in 0 until maxOf(a.size, b.size)) {
            a.getOrNull(i)?.let { toGadget(send.encrypt(ByteArray(0), it)) }
            b.getOrNull(i)?.let { toGadget(send.encrypt(ByteArray(0), it)) }
        }
    }

    val controlStreamId: Long get() = controlStream

    /** Muse closes the link; [abrupt] drops the connection without a closing handshake. */
    fun hangUp(abrupt: Boolean = false) {
        toGadget.close()
        closeWire(abrupt)
    }

    companion object {
        /** A VM behind a real WebSocket: [toGadget] sends one binary message, [close] closes or drops the socket. */
        fun overWire(scope: CoroutineScope, behaviour: Behaviour, toGadget: suspend (ByteArray) -> Unit, close: (abrupt: Boolean) -> Unit) =
            FakeMuseVm(scope, behaviour, null, toGadget, close)

        fun invokeMessage(id: String, command: String, params: JsonObject) = buildJsonObject {
            put("type", JsonPrimitive("req"))
            put("method", JsonPrimitive("link.invoke"))
            put("id", JsonPrimitive(id))
            put("command", JsonPrimitive(command))
            put("params", params)
        }
    }
}
