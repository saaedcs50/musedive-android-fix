// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.cue

import gg.neighbor.musedive.core.plan.PlanChars

/**
 * The notice when Muse has finished on the phone (the iPhone's FinishNotice). Muse's own words win when it said
 * something after its last job: whether the job did what was asked is in its words, not in the last result.
 */
object FinishNotice {
    sealed class Content {
        /** Title "Muse", body [message]. */
        data class Reply(val message: String) : Content()
        /** "Done ✓" or "Stopped ✕" with a fixed body; the app supplies the words in the phone's language. */
        data class Mark(val ok: Boolean) : Content()
    }

    /** About four lines of a notification. */
    const val MESSAGE_LENGTH = 140

    fun content(ok: Boolean, reply: String?): Content = message(reply)?.let { Content.Reply(it) } ?: Content.Mark(ok)

    /** The reply as one line: markdown marks and line breaks go, and a long one is cut. */
    fun message(reply: String?): String? {
        if (reply == null) return null
        val lines = reply.lines().map { raw ->
            var line = raw.replace("**", "").replace("__", "").replace("`", "").trim()
            line = line.trimStart('#')
            for (bullet in listOf("- ", "* ", "・")) if (line.startsWith(bullet)) line = line.removePrefix(bullet)
            line
        }
        val words = lines.joinToString(" ").split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        val line = words.joinToString(" ")
        val characters = PlanChars.graphemes(line)
        return if (characters.size > MESSAGE_LENGTH) characters.take(MESSAGE_LENGTH - 1).joinToString("") + "…" else line
    }

    /** Text for speech: the same clean-up, without the length cut. */
    fun speakable(reply: String): String =
        reply.lines().joinToString("\n") { it.replace("**", "").replace("__", "").replace("`", "").trimStart('#', ' ').removePrefix("- ") }
}
