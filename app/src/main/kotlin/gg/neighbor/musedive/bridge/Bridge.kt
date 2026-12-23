package gg.neighbor.musedive.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.R
import gg.neighbor.musedive.a11y.AccessibilityPhone
import gg.neighbor.musedive.a11y.AndroidClock
import gg.neighbor.musedive.core.command.PhoneDispatcher
import gg.neighbor.musedive.core.link.DeviceGuide
import gg.neighbor.musedive.core.link.GadgetTools
import gg.neighbor.musedive.core.link.LinkResult
import gg.neighbor.musedive.museDive
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*

/** Outbound WebSocket to the bridge Worker; no Muse gadget pairing involved. */
class Bridge(private val context: Context) {
    private val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)
    private val client = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val app = context.applicationContext.museDive
    private val dispatcher = PhoneDispatcher(
        phone = AccessibilityPhone(context),
        clock = AndroidClock,
        // Always block our own screen so Muse cannot read or change the bridge key.
        owner = {
            val p = app.prefs.policy.value
            p.copy(paused = p.paused || !app.prefs.agreed.value || prefs.getBoolean("stopped", false), blockedPackages = p.blockedPackages + BuildConfig.APPLICATION_ID)
                .hidingPanels(p.blockedPackages)
        },
    )
    private var socket: WebSocket? = null
    private var retry: Job? = null

    @Synchronized
    fun start() {
        retry?.cancel()
        socket?.cancel()
        socket = null
        if (!scope.isActive) return
        val url = prefs.getString("url", "").orEmpty().trim().trimEnd('/')
        val key = prefs.getString("key", "").orEmpty().trim()
        if (!url.startsWith("https://") || key.isEmpty()) return
        notifyState()
        val request = runCatching {
            Request.Builder().url("$url/phone").header("Authorization", "Bearer $key").build()
        }.getOrNull() ?: return status("bad URL or key")
        status("connecting")
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(buildJsonObject { put("tools", GadgetTools.commands) }.toString())
                status("connected")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                scope.launch {
                    val msg = Json.parseToJsonElement(text).jsonObject
                    val id = msg.getValue("id")
                    val command = msg.getValue("command").jsonPrimitive.content
                    val result = try {
                        if (command == "device.guide") {
                            // Static text, the same answer the gadget link gives.
                            LinkResult.ok(buildJsonObject { put("format", "markdown"); put("guide", DeviceGuide.text) })
                        } else {
                            dispatcher.handle(command, msg["params"]?.jsonObject ?: JsonObject(emptyMap()))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failure(e.javaClass.simpleName)
                    }
                    webSocket.send(buildJsonObject { put("id", id); put("result", result) }.toString())
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (code != 4000) again(webSocket, "closed $code") else replaced(webSocket)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                again(webSocket, "error ${response?.code ?: t.javaClass.simpleName}")
        })
    }

    /** Another device connected with this key. Not retried, so the two do not keep pushing each other off. */
    @Synchronized
    private fun replaced(from: WebSocket) {
        if (from !== socket || !scope.isActive) return
        status("replaced by another device: tap Save and connect")
        dispatcher.museGone()
    }

    @Synchronized
    private fun again(from: WebSocket, why: String) {
        if (from !== socket || !scope.isActive) return
        status(why)
        dispatcher.museGone()
        retry = scope.launch { delay(5000); start() }
    }

    /** Owner's Stop/Resume. While stopped every phone action is refused, so Muse cannot tap Resume. */
    fun setStopped(stopped: Boolean) {
        prefs.edit().putBoolean("stopped", stopped).commit()
        if (stopped) dispatcher.stopAll()
        notifyState()
    }

    private fun notifyState() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "MuseDive Bridge", NotificationManager.IMPORTANCE_LOW))
        val stopped = prefs.getBoolean("stopped", false)
        val intent = Intent(context, BridgeReceiver::class.java).setAction(if (stopped) BridgeReceiver.RESUME else BridgeReceiver.STOP)
        val tap = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_musedive)
            .setContentTitle(if (stopped) "MuseDive Bridge: stopped" else "MuseDive Bridge: Muse can control this phone")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, if (stopped) "استئناف" else "إيقاف", tap).build())
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    fun stop() {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        dispatcher.stopAll()
        scope.cancel()
        socket?.cancel()
    }

    private fun failure(why: String) = buildJsonObject { put("ok", false); put("error", why) }
    private fun status(text: String) = prefs.edit().putString("status", text).apply()

    private companion object {
        const val CHANNEL = "bridge"
        const val NOTIFICATION_ID = 4711
    }
}
