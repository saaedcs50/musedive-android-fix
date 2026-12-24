// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import gg.neighbor.musedive.museDive

/** Setup progress read from the live state each time (as the iPhone's SetupProgress), never from stored flags. */
data class SetupState(
    val agreed: Boolean,
    val accessibility: Boolean,
    val microphone: Boolean,
    val notifications: Boolean,
    val battery: Boolean,
    val paired: Boolean,
    val bridgeConfigured: Boolean = false,
) {
    /** Enough for Muse to use the phone; the rest only makes it nicer. */
    /** Pairing is optional: a configured Cloudflare bridge is a complete setup on its own. */
    val essentials: Boolean get() = agreed && accessibility && (paired || bridgeConfigured)

    companion object {
        fun read(context: Context): SetupState {
            val power = context.getSystemService(PowerManager::class.java)
            return SetupState(
                agreed = context.museDive.prefs.agreed.value,
                accessibility = accessibilityOn(context),
                microphone = granted(context, Manifest.permission.RECORD_AUDIO),
                notifications = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() &&
                    (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                        granted(context, Manifest.permission.POST_NOTIFICATIONS)),
                battery = power.isIgnoringBatteryOptimizations(context.packageName),
                paired = context.museDive.pairing.paired.value,
                bridgeConfigured = context.getSharedPreferences("bridge", Context.MODE_PRIVATE).let {
                    it.getString("url", "").orEmpty().startsWith("https://") &&
                        (it.contains("key_enc") || it.getString("key", "").orEmpty().isNotEmpty())
                },
            )
        }

        fun accessibilityOn(context: Context): Boolean {
            if (PilotAccessibilityService.current != null) return true
            val ours = ComponentName(context, PilotAccessibilityService::class.java)
            return context.getSystemService(AccessibilityManager::class.java)
                .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo.serviceInfo.let { s -> ComponentName(s.packageName, s.name) } == ours }
        }

        private fun granted(context: Context, permission: String) =
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }
}

/** Settings screens the setup opens. */
object SettingsLinks {
    fun accessibility() = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    fun appInfo(context: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
    fun battery() = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    fun defaultApps() = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)

    fun open(context: Context, intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }
}
