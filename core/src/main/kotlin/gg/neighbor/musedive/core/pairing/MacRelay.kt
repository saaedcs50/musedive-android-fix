// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.pairing

import gg.neighbor.musedive.core.muse.MuseBleFraming
import gg.neighbor.musedive.core.muse.MusePairingRecord
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/** The Mac only transports BLE packets. Pairing keys and the Muse HTTP check stay on Android. */
class MacRelay(private val responder: PairingResponder) {
    enum class Result { SAVED, REJECTED, STORAGE_ERROR, OFFLINE }

    suspend fun serve(
        input: InputStream,
        output: OutputStream,
        ready: () -> Unit,
        provision: suspend (MusePairingRecord) -> Result,
    ): Result {
        val reader = DataInputStream(input)
        val writer = DataOutputStream(output)
        writer.writeInt(0x4d443031)
        writer.flush()
        while (true) {
            val size = reader.readUnsignedShort()
            if (size == 0) {
                responder.disconnected()
                ready()
                continue
            }
            require(size <= MuseBleFraming.MAX_MESSAGE_BYTES)
            val limit = reader.readUnsignedShort()
            require(limit in 20..512)
            val step = responder.receive(ByteArray(size).also { reader.readFully(it) })
            fun send(messages: List<PairingResponder.Outgoing>) {
                for (message in messages) for (packet in message.packets(limit + 3)) {
                    writer.writeShort(packet.size)
                    writer.write(packet)
                }
                writer.flush()
            }
            send(step.outgoing)
            val record = step.provisioned ?: continue
            val result = provision(record)
            // Once saved, a disappearing cable cannot undo the pairing.
            runCatching {
                send(if (result == Result.STORAGE_ERROR) responder.storageFailed() else responder.verified(result == Result.SAVED))
                writer.writeShort(if (result == Result.SAVED) 0 else 65535)
                writer.flush()
            }
            return result
        }
    }
}
