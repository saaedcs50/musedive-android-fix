// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.fake

import gg.neighbor.musedive.core.link.FakeMuseVm
import java.io.IOException
import java.net.InetAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.internal.ws.RealWebSocket
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * [FakeMuse] on a real port of the host's loopback, for the app's emulator tests (reached through `adb reverse`)
 * and core's socket tests. It serves the Muse REST API, the Noise WebSocket (`/v1/noise`) and, under `/fake/`,
 * the control API a test uses to drive Muse's side ([FakeMuseControl]). Plain HTTP: only debug builds of the app
 * may be pointed at it.
 */
class FakeMuseServer(
    val muse: FakeMuse,
    private val scope: CoroutineScope,
    private val ownsScope: Boolean = false,
) : AutoCloseable {
    private val server = MockWebServer()
    private val control = FakeMuseControl(muse)

    /** Starts listening on 127.0.0.1; [port] 0 picks a free one. Returns the port. */
    fun start(port: Int = 0): Int {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = route(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), port)
        return server.port
    }

    val port: Int get() = server.port

    /** Where the app's debug link should point: REST root and Noise root. */
    val apiRoot: String get() = "http://127.0.0.1:$port"
    val noiseRoot: String get() = "ws://127.0.0.1:$port"

    override fun close() {
        muse.links.forEach { it.hangUp() }
        server.close()
        if (ownsScope) scope.cancel()
    }

    private fun route(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        val body = request.body?.toByteArray() ?: ByteArray(0)
        return when {
            path == "/v1/noise" -> noise(request)
            path.startsWith("/fake/") -> control.handle(request.method, path, { request.url.queryParameter(it) }, body)
                .let { (status, text) -> json(status, text) }
            else -> {
                val reply = muse.rest(request.method, path, { request.headers[it] }, body)
                reply?.let { json(it.status, it.body.decodeToString()) }
                    ?: MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
            }
        }
    }

    private fun noise(request: RecordedRequest): MockResponse {
        val (status, behaviour) = muse.upgrade(request.url.toString(), request.headers["Authorization"])
        if (status != null) return json(status, """{"error":"upgrade refused"}""")
        return MockResponse.Builder().webSocketUpgrade(LinkListener(behaviour)).build()
    }

    private inner class LinkListener(private val behaviour: FakeMuseVm.Behaviour) : WebSocketListener() {
        @Volatile private var vm: FakeMuseVm? = null

        override fun onOpen(webSocket: WebSocket, response: Response) {
            vm = muse.adopt(FakeMuseVm.overWire(scope, behaviour,
                toGadget = { webSocket.send(it.toByteString()) },
                close = { abrupt -> if (abrupt) drop(webSocket) else webSocket.close(1001, "muse hung up") }))
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            vm?.receiveFromGadget(bytes.toByteArray())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            vm?.gadgetClosed()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            vm?.gadgetClosed()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            vm?.gadgetClosed()
        }
    }

    /** Closes the TCP connection without a closing handshake, as a dead network or a crashed VM would. */
    private fun drop(webSocket: WebSocket) {
        // A server-side cancel() has no call to cancel in MockWebServer; failing the socket closes its streams.
        (webSocket as? RealWebSocket)?.failWebSocket(IOException("dropped by the fake Muse"), null, false)
    }

    private fun json(status: Int, text: String) =
        MockResponse.Builder().code(status).setHeader("Content-Type", "application/json").body(text).build()

    companion object {
        /** A server on its own threads, for a host process or a JVM test. */
        fun standalone(nodeId: String = "gadget-e2e001"): FakeMuseServer {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            return FakeMuseServer(FakeMuse(scope, nodeId), scope, ownsScope = true)
        }
    }
}
