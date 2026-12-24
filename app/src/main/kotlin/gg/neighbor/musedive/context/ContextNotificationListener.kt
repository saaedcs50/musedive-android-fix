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
import kotlinx.serialization.json.put

/**
 * Records notifications only after the owner's independent Context opt-in. Blocked (Details)
 * and banking/wallet/auth apps are excluded entirely; redaction applies before storage.
 * Nothing is ever sent or replied to.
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
        val extra = kotlinx.serialization.json.buildJsonObject {
            sender?.let { put("sender", Redactor.scrub(it)) }
            (conversation ?: sub)?.let { put("conversation", Redactor.scrub(it)) }
            put("key", sbn.key)
        }.toString()
        ContextCollector.record(
            this, ContextPrefs.NOTIFICATIONS, "notification",
            pkg = sbn.packageName, title = title, body = body, extra = extra, ts = sbn.postTime,
        )
    }

}

/** Reboot: re-arm the WorkManager periodic work (only if the owner opted in). */
class ContextTickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        ContextCollector.schedule(context)
    }
}
