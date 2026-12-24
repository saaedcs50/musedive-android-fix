// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.context

import java.security.MessageDigest
import java.util.UUID

/** One collected context event. [extra] is a small JSON object string, already scrubbed. */
data class ContextEvent(
    val id: String = UUID.randomUUID().toString(),
    val ts: Long,
    val type: String,
    val pkg: String? = null,
    val title: String? = null,
    val body: String? = null,
    val extra: String? = null,
) {
    val dedupKey: String get() = ContextLogic.dedupKey(this)
}

/** Pure decisions, unit-tested without Android: dedup, retention, batching, throttling. */
object ContextLogic {
    const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000
    const val BATCH_LIMIT = 200
    const val UPLOAD_INTERVAL_MS = 60L * 60 * 1000
    const val FOREGROUND_MIN_GAP_MS = 5_000L
    const val FOREGROUND_REPEAT_MS = 60_000L

    /**
     * Same type/app/text inside the same minute is one event (notification reposts, accessibility
     * storms). A genuinely repeated message a minute later is a new event.
     */
    fun dedupKey(e: ContextEvent): String {
        val raw = listOf(e.type, e.pkg.orEmpty(), e.title.orEmpty(), e.body.orEmpty(), (e.ts / 60_000).toString())
            .joinToString("\u001F")
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun retentionCutoff(now: Long): Long = now - RETENTION_MS

    fun isExpired(ts: Long, now: Long): Boolean = ts < retentionCutoff(now)

    /** Oldest first, capped; the rest stays queued for the next hourly batch. */
    fun selectBatch(pending: List<ContextEvent>, limit: Int = BATCH_LIMIT): List<ContextEvent> =
        pending.sortedBy { it.ts }.take(limit.coerceAtLeast(0))

    fun uploadDue(lastUploadMs: Long, now: Long): Boolean =
        lastUploadMs <= 0 || now - lastUploadMs >= UPLOAD_INTERVAL_MS

    /**
     * Foreground changes: record a new app/screen, throttle bursts, and do not re-record the
     * identical screen within a minute.
     */
    fun shouldRecordForeground(
        lastPkg: String?, lastTitle: String?, lastTs: Long,
        pkg: String, title: String?, now: Long,
    ): Boolean {
        if (now - lastTs < FOREGROUND_MIN_GAP_MS && pkg == lastPkg) return false
        if (pkg == lastPkg && title == lastTitle && now - lastTs < FOREGROUND_REPEAT_MS) return false
        return true
    }
}
