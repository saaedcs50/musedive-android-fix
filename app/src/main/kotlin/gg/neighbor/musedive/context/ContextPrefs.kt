// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.context

import android.content.Context

/**
 * Owner switches for the Context Collector. Privacy model (test15, after external review):
 * nothing collects or uploads until the owner gives an independent opt-in on the Context
 * screen, on top of the original disclosure agreement. Every source defaults OFF.
 * Collection and upload are separate switches; the global bridge Stop overrides both.
 */
object ContextPrefs {
    const val NOTIFICATIONS = "src_notifications"
    const val USAGE = "src_usage"
    const val FOREGROUND = "src_foreground"
    const val STATE = "src_state"
    private const val OPT_IN = "opt_in_v2"
    private const val UPLOAD = "upload_enabled"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("context", Context.MODE_PRIVATE)

    /** Independent Context Collector consent; false until explicitly granted in ContextActivity. */
    fun optedIn(context: Context): Boolean = prefs(context).getBoolean(OPT_IN, false)

    fun setOptedIn(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(OPT_IN, value).apply()
        if (!value) setAll(context, false)
    }

    /** Original MuseDive disclosure agreement (settings/disclosure_agreed). */
    fun agreed(context: Context): Boolean =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getBoolean("disclosure_agreed", false)

    fun enabled(context: Context, source: String): Boolean =
        prefs(context).getBoolean(source, false)

    fun setEnabled(context: Context, source: String, value: Boolean) {
        prefs(context).edit().putBoolean(source, value).apply()
    }

    fun setAll(context: Context, value: Boolean) {
        prefs(context).edit()
            .putBoolean(NOTIFICATIONS, value).putBoolean(USAGE, value)
            .putBoolean(FOREGROUND, value).putBoolean(STATE, value).apply()
    }

    /** Upload is separate from collection: stopping collection must not silently upload the queue. */
    fun uploadEnabled(context: Context): Boolean = prefs(context).getBoolean(UPLOAD, true)

    fun setUploadEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(UPLOAD, value).apply()
    }

    /** The owner's global Stop (bridge notification / Bridge screen) also stops collection. */
    fun stopped(context: Context): Boolean =
        context.applicationContext.getSharedPreferences("bridge", Context.MODE_PRIVATE)
            .getBoolean("stopped", false)

    fun collecting(context: Context, source: String): Boolean =
        optedIn(context) && agreed(context) && enabled(context, source) && !stopped(context)

    fun uploadAllowed(context: Context): Boolean =
        optedIn(context) && agreed(context) && uploadEnabled(context) && !stopped(context)

    /** Apps the owner blocked in Details: excluded from every collection source, not just control. */
    fun blockedPackages(context: Context): Set<String> =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getStringSet("blocked_packages", emptySet()).orEmpty().toSet()

    fun lastUpload(context: Context): Long = prefs(context).getLong("last_upload", 0L)

    fun setLastUpload(context: Context, ms: Long) {
        prefs(context).edit().putLong("last_upload", ms).apply()
    }

    fun lastUploadStatus(context: Context): String =
        prefs(context).getString("last_upload_status", "never").orEmpty()

    fun setLastUploadStatus(context: Context, status: String) {
        prefs(context).edit().putString("last_upload_status", status).apply()
    }
}
