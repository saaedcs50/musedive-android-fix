// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.cue

/** Where a spoken turn is. */
enum class TalkPhase { IDLE, PREPARING, LISTENING, SENDING, THINKING, ANSWERING }

/**
 * When Muse's work on the phone began and ended, from its commands and replies (the iPhone's WorkCue). Times are
 * in seconds on any monotonic clock.
 */
class WorkCue {
    sealed class Event {
        data object Began : Event()
        data class Finished(val ok: Boolean, val reply: String?) : Event()
    }

    private var working = false
    private var lastReply: Double? = null
    private val replies = mutableListOf<String>()
    private var lastEnd: Pair<Double, Boolean>? = null

    val isWorking: Boolean get() = working

    fun begin(time: Double): Event? {
        forgetReplies()
        if (working) return null
        working = true
        lastEnd = null
        return Event.Began
    }

    fun end(time: Double, ok: Boolean) {
        lastEnd = time to ok
        forgetReplies()
    }

    /** Muse read the screen (not a job of its own): a reply before this was not its answer. */
    fun invoked() = forgetReplies()

    fun replied(time: Double, text: String? = null) {
        val end = lastEnd ?: return
        if (!working || time <= end.first) return
        lastReply = time
        if (text != null) replies += text
    }

    fun check(time: Double, commandsAtWork: Int, phase: TalkPhase): Event? {
        val end = lastEnd ?: return null
        if (!working || commandsAtWork != 0) return null
        val reply = lastReply
        if (reply != null) {
            if (time - reply < REPLY_GRACE_S) return null
        } else {
            val quiet = time - end.first
            val waiting = phase == TalkPhase.SENDING || phase == TalkPhase.THINKING || phase == TalkPhase.ANSWERING
            if (quiet < QUIET_S || (waiting && quiet < LONGEST_WAIT_S)) return null
        }
        working = false
        val said = replies.takeIf { it.isNotEmpty() }?.joinToString("\n")
        return Event.Finished(end.second, said)
    }

    private fun forgetReplies() {
        lastReply = null
        replies.clear()
    }

    companion object {
        /** Muse thinks a few seconds between two tool calls: shorter splits one job in two, longer delays the cue. */
        const val QUIET_S = 6.0
        /** Muse calls a tool within 1–2 s of announcing it; after 2.5 s the reply is its answer (safe 1.5–4 s). */
        const val REPLY_GRACE_S = 2.5
        /** Bound on the silence when Muse never replies after its last command. */
        const val LONGEST_WAIT_S = 30.0

        /** Reading the screen alone is not a job; acting is. */
        fun isJob(command: String) = command.startsWith("phone.") && command != "phone.screen"

        /** The owner is already giving the next instruction while preparing or listening: no sound then. */
        fun maySound(phase: TalkPhase) = phase != TalkPhase.PREPARING && phase != TalkPhase.LISTENING
    }
}

/** What a press of any talk trigger does (the iPhone's round button: one press, stay on the current screen). */
object TalkPress {
    enum class Action { START_LISTENING, SEND_NOW, NEW_TURN }

    /** Listening → send now. Otherwise a new turn; Muse's work on the phone goes on (a press never stops it). */
    fun action(phase: TalkPhase): Action = when (phase) {
        TalkPhase.LISTENING -> Action.SEND_NOW
        TalkPhase.IDLE -> Action.START_LISTENING
        TalkPhase.PREPARING -> Action.SEND_NOW
        TalkPhase.SENDING, TalkPhase.THINKING, TalkPhase.ANSWERING -> Action.NEW_TURN
    }
}
