// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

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

/**
 * The link's socket and REST client over OkHttp on the JVM, set up as the app's `OkHttpLink.kt` is (same timeouts
 * and ping), so core's tests can run a whole link over real sockets against the fake Muse server.
 */
class JvmOkHttpLink(
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build(),
) {
    val http = MuseHttp { request ->
        suspendCancellableCoroutine { cont ->
            val builder = Request.Builder().url(request.url)
            request.headers.forEach { (name, value) -> builder.addHeader(name, value) }
            builder.method(request.method, request.body?.toRequestBody() ?: if (request.method == "POST") ByteArray(0).toRequestBody() else null)
            val call = client.newCall(builder.build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val reply = response.use { runCatching { HttpReply(it.code, it.body.bytes()) }.getOrNull() }
                    if (cont.isActive) cont.resume(reply)
                }
            })
        }
    }

    val sockets = LinkSocketFactory { url, headers ->
        val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.addHeader(name, value) }
        val ws = client.newWebSocket(builder.build(), object : WebSocketListener() {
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
        })
        object : LinkSocket {
            override suspend fun send(bytes: ByteArray) {
                if (!ws.send(bytes.toByteString())) throw LinkClosedException("send failed")
            }

            override suspend fun receive(): ByteArray = try {
                incoming.receive()
            } catch (e: ClosedReceiveChannelException) {
                throw LinkClosedException("closed")
            }

            override fun close() {
                ws.cancel()
                incoming.close(LinkClosedException("closed by the phone"))
            }
        }
    }
}
