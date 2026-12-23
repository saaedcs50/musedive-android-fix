// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.MuseServiceFrame
import gg.neighbor.musedive.core.muse.MuseServiceFrame.Payload
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred

/**
 * The session's streams other than the control stream: requests waiting for one whole reply (uploads, the voice
 * note) and streams read as they arrive (the reply subscription). Frames for unknown streams are dropped.
 */
internal class SideStreams {
    class PendingReply {
        var status = 0
        val body = ByteArrayOutputStream()
        val reply = CompletableDeferred<HttpReply?>()

        fun finish() {
            reply.complete(HttpReply(status, body.toByteArray()))
        }
    }

    private val handlers = ConcurrentHashMap<Long, (MuseServiceFrame) -> Unit>()
    private val pending = ConcurrentHashMap<Long, PendingReply>()

    fun expectReply(streamId: Long): PendingReply = PendingReply().also { pending[streamId] = it }

    fun listen(streamId: Long, onFrame: (MuseServiceFrame) -> Unit) {
        handlers[streamId] = onFrame
    }

    fun forget(streamId: Long) {
        handlers.remove(streamId)
        pending.remove(streamId)
    }

    fun deliver(frame: MuseServiceFrame) {
        val sid = frame.streamId
        handlers[sid]?.let { it(frame); return }
        val waiting = pending[sid] ?: return
        when (val p = frame.payload) {
            is Payload.Response -> {
                waiting.status = p.response.status
                waiting.body.write(p.response.body)
                if (p.response.endBody) waiting.finish()
            }
            is Payload.Body -> {
                waiting.body.write(p.chunk.data)
                if (p.chunk.endBody) waiting.finish()
            }
            is Payload.Reset -> waiting.reply.complete(null)
            is Payload.Request, null -> Unit
        }
    }

    /** The session ended: every waiting request gets null. */
    fun closeAll() {
        pending.values.forEach { it.reply.complete(null) }
        pending.clear()
        handlers.clear()
    }
}
