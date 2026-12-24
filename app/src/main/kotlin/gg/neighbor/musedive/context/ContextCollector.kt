// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.context

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.LocationManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import gg.neighbor.musedive.bridge.SecureKeyStore
import java.util.concurrent.TimeUnit
import kotlin.math.round
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The Context Collector: gathers the owner's own usage context (notifications, app usage,
 * foreground app/screen, light device state) into a local queue and uploads hourly batches to
 * the bridge Worker. Collection and summarisation only: it never sends or replies to anyone.
 * Every text passes [Redactor] before storage; the global Stop switch halts everything.
 */
object ContextCollector {
    @Volatile private var store: ContextStore? = null

    fun store(context: Context): ContextStore =
        store ?: synchronized(this) { store ?: ContextStore(context).also { store = it } }

    /** Store one event if its source is on and Stop is off. Text is scrubbed here, always. */
    fun record(
        context: Context, source: String, type: String,
        pkg: String? = null, title: String? = null, body: String? = null, extra: String? = null,
        ts: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!ContextPrefs.collecting(context, source)) return false
        // Blocked (Details) and banking/wallet/auth apps are excluded from ALL sources.
        if (pkg != null && (pkg in ContextPrefs.blockedPackages(context) ||
                Redactor.isSensitive(pkg, title))
        ) return false
        val (t, b) = if (type == "notification") Redactor.scrubNotification(pkg, title, body)
        else Redactor.scrub(title) to Redactor.scrub(body)
        return store(context).insert(
            ContextEvent(ts = ts, type = type, pkg = pkg, title = t, body = b, extra = extra)
        )
    }

    /** Hourly heartbeat via WorkManager: survives process death, retries with network. */
    fun tick(context: Context) {
        if (!ContextPrefs.optedIn(context)) return
        runCatching {
            WorkManager.getInstance(context.applicationContext).enqueue(
                OneTimeWorkRequestBuilder<ContextWorker>().build(),
            )
        }
    }

    fun schedule(context: Context) {
        val app = context.applicationContext
        // Never crash app startup if WorkManager init is unavailable (e.g. unit tests).
        val wm = runCatching { WorkManager.getInstance(app) }.getOrNull() ?: return
        if (!ContextPrefs.optedIn(app)) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<ContextWorker>(1, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
            )
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    const val WORK_NAME = "context-collector-hourly"

    // ---- UsageStats: per-app foreground time, opens and sessions over the last 24h. ----

    fun usageAccessGranted(context: Context): Boolean {
        val appOps = context.getSystemService(android.app.AppOpsManager::class.java) ?: return false
        val mode = appOps.checkOpNoThrow(
            android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
            android.os.Process.myUid(), context.packageName,
        )
        return mode == android.app.AppOpsManager.MODE_ALLOWED
    }

    fun usageSnapshot(context: Context) {
        if (!ContextPrefs.collecting(context, ContextPrefs.USAGE) || !usageAccessGranted(context)) return
        val now = System.currentTimeMillis()
        val dayAgo = now - 24 * 60 * 60 * 1000
        val manager = context.getSystemService(UsageStatsManager::class.java) ?: return
        val opens = mutableMapOf<String, Int>()
        val events = manager.queryEvents(dayAgo, now)
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                opens[event.packageName] = (opens[event.packageName] ?: 0) + 1
            }
        }
        val excluded = ContextPrefs.blockedPackages(context)
        val stats = manager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, dayAgo, now)
            .filter {
                it.totalTimeInForeground > 0 && it.packageName !in excluded &&
                    !Redactor.isSensitive(it.packageName, null)
            }
            .sortedByDescending { it.totalTimeInForeground }
            .take(30)
        if (stats.isEmpty()) return
        val extra = buildJsonObject {
            put("window_hours", 24)
            put("apps", buildJsonArray {
                for (s in stats) add(buildJsonObject {
                    put("pkg", s.packageName)
                    put("foreground_ms", s.totalTimeInForeground)
                    put("opens", opens[s.packageName] ?: 0)
                    put("last_used", s.lastTimeUsed)
                })
            })
        }.toString()
        // One usage event per hour bucket; dedup collapses repeats inside the minute.
        record(context, ContextPrefs.USAGE, "usage", title = "app usage, last 24h", extra = extra, ts = now)
    }

    // ---- Light state snapshot: battery, network, now playing, last known place. ----

    fun stateSnapshot(context: Context) {
        if (!ContextPrefs.collecting(context, ContextPrefs.STATE)) return
        val extra = buildJsonObject {
            battery(context)?.let { (level, charging) ->
                put("battery_pct", level); put("charging", charging)
            }
            put("network", networkKind(context))
            nowPlaying(context)?.let { put("now_playing", it) }
            lastPlace(context)?.let { put("place", it) }
        }.toString()
        record(context, ContextPrefs.STATE, "state", title = "device state", extra = extra)
    }

    private fun battery(context: Context): Pair<Int, Boolean>? {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return null
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return (level * 100 / scale) to charging
    }

    private fun networkKind(context: Context): String {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return "unknown"
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "offline"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    }

    /** Needs the notification-listener grant; returns null quietly without it. */
    private fun nowPlaying(context: Context): JsonObject? {
        return runCatching {
            val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
            val component = ComponentName(context, ContextNotificationListener::class.java)
            val session = manager.getActiveSessions(component)
                .firstOrNull {
                    it.playbackState?.state == PlaybackState.STATE_PLAYING &&
                        it.packageName !in ContextPrefs.blockedPackages(context) &&
                        !Redactor.isSensitive(it.packageName, null)
                }
                ?: return null
            val meta = session.metadata
            buildJsonObject {
                put("app", session.packageName)
                meta?.getString(MediaMetadata.METADATA_KEY_TITLE)?.let { put("title", Redactor.scrub(it)) }
                meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.let { put("artist", Redactor.scrub(it)) }
            }
        }.getOrNull()
    }

    /** Last known location only (no GPS polling), as a place label when geocoding works. */
    private fun lastPlace(context: Context): JsonObject? {
        val fine = context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            val manager = context.getSystemService(LocationManager::class.java) ?: return null
            val location = manager.getProviders(true)
                .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.time } ?: return null
            val label = runCatching {
                @Suppress("DEPRECATION")
                Geocoder(context, Locale.getDefault())
                    .getFromLocation(location.latitude, location.longitude, 1)
                    ?.firstOrNull()?.let { listOfNotNull(it.subLocality, it.locality).joinToString(", ") }
            }.getOrNull()?.takeIf { it.isNotBlank() }
            // Coarse area only (~1 km grid): raw coordinates never leave the phone.
            buildJsonObject {
                label?.let { put("label", it) }
                put("area_lat", round(location.latitude * 100) / 100)
                put("area_lon", round(location.longitude * 100) / 100)
                put("precision", "approx_1km")
                put("at", location.time)
            }
        }.getOrNull()
    }

    // ---- Hourly batch upload to the bridge Worker (/context-push, PHONE_KEY). ----

    /** Returns a short status string; safe to call from a background thread only. */
    fun upload(context: Context, force: Boolean = false): String {
        val app = context.applicationContext
        if (!ContextPrefs.uploadAllowed(app)) return "upload off (no opt-in, upload switch off, or Stop)"
        val now = System.currentTimeMillis()
        if (!force && !ContextLogic.uploadDue(ContextPrefs.lastUpload(app), now)) return "not due"
        val prefs = app.getSharedPreferences("bridge", Context.MODE_PRIVATE)
        val base = prefs.getString("url", "").orEmpty().trim().trimEnd('/')
        val key = SecureKeyStore.read(app).trim()
        if (!base.startsWith("https://") || key.isEmpty()) return "bridge not configured"
        val batch = store(app).pending()
        if (batch.isEmpty()) {
            ContextPrefs.setLastUpload(app, now)
            ContextPrefs.setLastUploadStatus(app, "ok: nothing pending")
            return "nothing pending"
        }
        val payload = buildJsonObject {
            put("events", buildJsonArray {
                for (e in batch) add(buildJsonObject {
                    put("id", e.id); put("ts", e.ts); put("type", e.type)
                    e.pkg?.let { put("pkg", it) }
                    e.title?.let { put("title", it) }
                    e.body?.let { put("body", it) }
                    e.extra?.let { put("extra", Json.parseToJsonElement(it)) }
                })
            })
        }.toString()
        val status = runCatching {
            val conn = URL("$base/context-push").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.connectTimeout = 10_000; conn.readTimeout = 15_000
            conn.doOutput = true
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in 200..299) {
                store(app).markUploaded(batch.map { it.id })
                ContextPrefs.setLastUpload(app, now)
                "ok: ${batch.size} events"
            } else {
                "worker HTTP $code"
            }
        }.getOrElse { "failed: ${it.javaClass.simpleName}" }
        ContextPrefs.setLastUploadStatus(app, status)
        store(app).prune(now)
        return status
    }

    /** Delete every context event stored on the Worker. Returns a short status. */
    fun deleteOnWorker(context: Context): String {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("bridge", Context.MODE_PRIVATE)
        val base = prefs.getString("url", "").orEmpty().trim().trimEnd('/')
        val key = SecureKeyStore.read(app).trim()
        if (!base.startsWith("https://") || key.isEmpty()) return "bridge not configured"
        return runCatching {
            val conn = URL("$base/context-delete").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.connectTimeout = 10_000; conn.readTimeout = 15_000
            conn.doOutput = true
            conn.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode in 200..299) "ok: worker context deleted"
            else "worker HTTP ${conn.responseCode}"
        }.getOrElse { "failed: ${it.javaClass.simpleName}" }
    }
}

/** Periodic snapshot + upload. WorkManager owns timing, network constraint and retries. */
class ContextWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!ContextPrefs.optedIn(applicationContext)) return Result.success()
        runCatching { ContextCollector.usageSnapshot(applicationContext) }
        runCatching { ContextCollector.stateSnapshot(applicationContext) }
        val status = runCatching { ContextCollector.upload(applicationContext) }
            .getOrElse { "failed" }
        return if (status.startsWith("failed") || status.startsWith("worker HTTP")) {
            Result.retry()
        } else {
            Result.success()
        }
    }
}
