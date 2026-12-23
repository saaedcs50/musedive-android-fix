// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.fake

import kotlin.system.exitProcess

/**
 * Runs [FakeMuseServer] on the host for the app's emulator tests: `FakeMuseMainKt [port] [max-minutes]`.
 * Prints `FAKE_MUSE_READY port=<port>` once it listens; stops when killed or after max-minutes, so a cancelled
 * build never leaves it running for long.
 */
fun main(args: Array<String>) {
    val port = args.getOrNull(0)?.toIntOrNull() ?: 0
    val maxMinutes = args.getOrNull(1)?.toLongOrNull() ?: 30
    val server = FakeMuseServer.standalone()
    val bound = server.start(port)
    Runtime.getRuntime().addShutdownHook(Thread { server.close() })
    println("FAKE_MUSE_READY port=$bound")
    System.out.flush()
    Thread.sleep(maxMinutes * 60_000)
    exitProcess(0)
}
