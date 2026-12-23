// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.link

import gg.neighbor.musedive.core.link.HttpReply
import gg.neighbor.musedive.core.link.HttpRequest
import gg.neighbor.musedive.core.link.LinkClosedException
import gg.neighbor.musedive.core.link.LinkSocket
import gg.neighbor.musedive.core.link.LinkSocketFactory
import gg.neighbor.musedive.core.link.MuseHttp
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** One OkHttp client for the Muse REST API and the Noise WebSocket. */
object MuseClient {
    val okHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            // Replaces the iPhone's ping task: keeps NAT and the VM's idle timer from closing a quiet link.
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
}

class OkHttpMuseHttp(
    private val client: OkHttpClient = MuseClient.okHttp,
    private val onNetworkError: (IOException) -> Unit = {},
) : MuseHttp {
    override suspend fun send(request: HttpRequest): HttpReply? = suspendCancellableCoroutine { cont ->
        val builder = Request.Builder().url(request.url)
        request.headers.forEach { (name, value) -> builder.addHeader(name, value) }
        builder.method(request.method, request.body?.toRequestBody() ?: if (request.method == "POST") ByteArray(0).toRequestBody() else null)
        val call = client.newCall(builder.build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                onNetworkError(e)
                if (cont.isActive) cont.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val reply = try {
                    response.use { HttpReply(it.code, it.body.bytes()) }
                } catch (e: IOException) {
                    onNetworkError(e)
                    null
                }
                if (cont.isActive) cont.resume(reply)
            }
        })
    }
}

class OkHttpSockets(private val client: OkHttpClient = MuseClient.okHttp) : LinkSocketFactory {
    override fun open(url: String, headers: List<Pair<String, String>>): LinkSocket {
        val socket = OkHttpLinkSocket()
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.addHeader(name, value) }
        socket.attach(client.newWebSocket(builder.build(), socket.listener))
        return socket
    }
}

/** Binary messages in arrival order; a refused upgrade carries its HTTP status (401 stale token, 403 refused). */
class OkHttpLinkSocket : LinkSocket {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    @Volatile private var ws: WebSocket? = null

    val listener = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            incoming.trySend(bytes.toByteArray())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            incoming.close(LinkClosedException("closed by Muse ($code)"))
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            incoming.close(LinkClosedException("closed ($code)"))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            incoming.close(LinkClosedException(t.message ?: "connection failed", response?.code))
        }
    }

    fun attach(socket: WebSocket) {
        ws = socket
    }

    override suspend fun send(bytes: ByteArray) {
        val socket = ws ?: throw LinkClosedException("not connected")
        if (!socket.send(bytes.toByteString())) throw LinkClosedException("send failed")
    }

    override suspend fun receive(): ByteArray = try {
        incoming.receive()
    } catch (e: ClosedReceiveChannelException) {
        throw LinkClosedException("closed")
    }

    override fun close() {
        ws?.cancel()
        incoming.close(LinkClosedException("closed by the phone"))
    }
}
