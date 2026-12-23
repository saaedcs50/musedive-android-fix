// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

/**
 * Follows the phone's default network by its id, to tell a move to another network (Wi-Fi to mobile data and back)
 * from the first report or a repeat. A link opened on the network that was left may be dead without knowing it
 * for up to two ping intervals, so a move is worth reopening the link at once ([GadgetConnection.networkChanged]).
 */
class DefaultNetwork {
    private var current: Long? = null

    /** True when [id] replaces another network. */
    @Synchronized
    fun available(id: Long): Boolean {
        val moved = current != null && current != id
        current = id
        return moved
    }
}
