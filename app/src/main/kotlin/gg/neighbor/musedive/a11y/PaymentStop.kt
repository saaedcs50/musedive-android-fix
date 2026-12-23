package gg.neighbor.musedive.a11y

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import gg.neighbor.musedive.R
import gg.neighbor.musedive.cue.Notifications
import gg.neighbor.musedive.ui.SettingsLinks

internal object PaymentStop {
    const val ID = 4
    private val packages = setOf("jp.ne.paypay.android.app")

    fun matches(type: Int, name: CharSequence?) =
        type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && name != null && name.toString() in packages

    fun remind(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        val settings = PendingIntent.getActivity(context, ID, SettingsLinks.accessibility(), PendingIntent.FLAG_IMMUTABLE)
        val body = context.getString(R.string.payment_stop_body)
        manager.notify(ID, Notification.Builder(context, Notifications.CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_talk)
            .setContentTitle(context.getString(R.string.payment_stop_title))
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(settings)
            .setOnlyAlertOnce(true)
            .build())
    }

    fun dismiss(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)
}
