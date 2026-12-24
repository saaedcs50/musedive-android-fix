// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.context

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Records every notification the owner receives — including personal WhatsApp, by his explicit
 * order (2026-12-24), with no app exceptions. Redaction still applies before storage, and
 * banking/wallet notifications keep only the minimum. Nothing is ever sent or replied to.
 */
class ContextNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        ContextCollector.schedule(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn?.notification ?: return
        if (sbn.packageName == packageName) return // our own bridge/context notices
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0 &&
            n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0
        ) return // persistent service notices are noise, not context
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        val conversation = if (Build.VERSION.SDK_INT >= 28) {
            extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        } else null
        // MessagingStyle: sender + conversation when the app provides them (WhatsApp does).
        var sender: String? = null
        var lastMessage: String? = null
        val style = androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        if (style != null) {
            val last = style.messages.lastOrNull()
            sender = if (Build.VERSION.SDK_INT >= 28) {
                last?.person?.name?.toString()
            } else {
                last?.person?.name?.toString()
            }
            lastMessage = last?.text?.toString()
        }
        val body = listOfNotNull(lastMessage, big, text).firstOrNull { it.isNotBlank() }
        val extra = buildString {
            append("{")
            val parts = mutableListOf<String>()
            sender?.let { parts += "\"sender\":${jsonString(Redactor.scrub(it))}" }
            (conversation ?: sub)?.let { parts += "\"conversation\":${jsonString(Redactor.scrub(it))}" }
            parts += "\"key\":${jsonString(sbn.key)}"
            append(parts.joinToString(","))
            append("}")
        }
        ContextCollector.record(
            this, ContextPrefs.NOTIFICATIONS, "notification",
            pkg = sbn.packageName, title = title, body = body, extra = extra, ts = sbn.postTime,
        )
    }

    private fun jsonString(value: String?): String =
        "\"" + (value ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r") + "\""
}

/** Hourly tick + reboot: snapshots and the batch upload survive restarts. */
class ContextTickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        ContextCollector.tick(context)
    }
}
