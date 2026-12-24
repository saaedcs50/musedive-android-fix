// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.context

import android.content.Context

/**
 * Owner switches for the Context Collector. Sources default ON: the owner explicitly asked for
 * maximum context (2026-12-24). System permissions still gate actual collection, and the global
 * bridge Stop switch overrides every toggle here.
 */
object ContextPrefs {
    const val NOTIFICATIONS = "src_notifications"
    const val USAGE = "src_usage"
    const val FOREGROUND = "src_foreground"
    const val STATE = "src_state"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("context", Context.MODE_PRIVATE)

    fun enabled(context: Context, source: String): Boolean =
        prefs(context).getBoolean(source, true)

    fun setEnabled(context: Context, source: String, value: Boolean) {
        prefs(context).edit().putBoolean(source, value).apply()
    }

    fun setAll(context: Context, value: Boolean) {
        prefs(context).edit()
            .putBoolean(NOTIFICATIONS, value).putBoolean(USAGE, value)
            .putBoolean(FOREGROUND, value).putBoolean(STATE, value).apply()
    }

    /** The owner's global Stop (bridge notification / Bridge screen) also stops collection. */
    fun stopped(context: Context): Boolean =
        context.applicationContext.getSharedPreferences("bridge", Context.MODE_PRIVATE)
            .getBoolean("stopped", false)

    fun collecting(context: Context, source: String): Boolean =
        enabled(context, source) && !stopped(context)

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
