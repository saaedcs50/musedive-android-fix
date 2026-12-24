package gg.neighbor.musedive.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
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
import kotlinx.coroutines.channels.Channel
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
    // One queue, one consumer: commands run in arrival order, never reordered by scheduling.
    private val inbox = Channel<Pair<WebSocket, String>>(32) // bounded: reject under pressure, never queue unboundedly
    private var retry: Job? = null

    init {
        scope.launch {
            for ((webSocket, text) in inbox) handleMessage(webSocket, text)
        }
    }

    private suspend fun handleMessage(webSocket: WebSocket, text: String) {
        val received = SystemClock.elapsedRealtime()
        val msg = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val id = msg["id"] ?: return
        val command = (msg["command"] as? JsonPrimitive)?.content ?: return
        val result = try {
            if (command == "device.guide") {
                LinkResult.ok(buildJsonObject { put("format", "markdown"); put("guide", DeviceGuide.text) })
            } else {
                perform(command, msg["params"]?.jsonObject ?: JsonObject(emptyMap()))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(e.javaClass.simpleName)
        }
        webSocket.send(buildJsonObject { put("id", id); put("result", result); put("phone_ms", SystemClock.elapsedRealtime() - received) }.toString())
    }

    @Synchronized
    fun start() {
        retry?.cancel()
        socket?.cancel()
        socket = null
        if (!scope.isActive) return
        val url = prefs.getString("url", "").orEmpty().trim().trimEnd('/')
        val key = SecureKeyStore.read(context).trim()
        if (!url.startsWith("https://") || key.isEmpty()) return
        notifyState()
        val request = runCatching {
            Request.Builder().url("$url/phone").header("Authorization", "Bearer $key").build()
        }.getOrNull() ?: return status("bad URL or key")
        status("connecting")
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(buildJsonObject { put("tools", bridgeTools()) }.toString())
                status("connected")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (inbox.trySend(webSocket to text).isFailure) {
                    // Queue full: answer busy immediately instead of silently piling up.
                    val id = runCatching {
                        Json.parseToJsonElement(text).jsonObject["id"]
                    }.getOrNull()
                    if (id != null) {
                        webSocket.send(
                            buildJsonObject {
                                put("id", id)
                                put("result", buildJsonObject {
                                    put("ok", false)
                                    put("error", "phone busy: command queue full, retry shortly")
                                })
                                put("phone_ms", 0)
                            }.toString(),
                        )
                    }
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
    private suspend fun perform(command: String, params: JsonObject): JsonObject {
        // The bridge has nowhere to upload to; left on, phone.screen takes a screenshot only to throw it away.
        val args = if (command == "phone.screen") JsonObject(params + ("upload" to JsonPrimitive(false))) else params
        val result = dispatcher.handle(command, args)
        val wantsImage = command in ACTIONS_WITH_IMAGE && (params["include_image"] as? JsonPrimitive)?.booleanOrNull == true
        if (!wantsImage || (result["ok"] as? JsonPrimitive)?.booleanOrNull != true) return result
        // A normal capture command, so Stop and the blocked apps are checked again.
        val shot = dispatcher.handle("camera.capture", JsonObject(emptyMap()))
        val image = shot["payload"] as? JsonObject
        val extra = if (image == null) {
            mapOf("image_unavailable" to (shot["error"] ?: JsonPrimitive("failed")))
        } else {
            mapOf("data_base64" to image.getValue("data_base64"), "image_width" to image.getValue("width"), "image_height" to image.getValue("height"))
        }
        val payload = (result["payload"] as? JsonObject).orEmpty() + extra
        return JsonObject(result + ("payload" to JsonObject(payload)))
    }

    /** The shared tool list, plus the parameters only the bridge offers. */
    private fun bridgeTools() = JsonObject(GadgetTools.commands.mapValues { (name, definition) ->
        if (name !in ACTIONS_WITH_IMAGE) return@mapValues definition
        fun param(type: String, description: String) = buildJsonObject { put("type", type); put("description", description) }
        val tool = definition.jsonObject
        val extra = buildMap {
            put("include_image", param("boolean", "Also return a screenshot taken after the screen settles. Use for icon-only screens and games instead of a separate camera_capture."))
            if (name == "phone.swipe") put("wait_s", param("number", "Fixed delay in seconds (0.1-5) instead of waiting for the screen to settle."))
        }
        JsonObject(tool + ("optional" to JsonObject(tool.getValue("optional").jsonObject + extra)))
    })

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
        if (stopped) {
            dispatcher.stopAll()
            // Stop means stop: the wake-phrase microphone goes off too.
            prefs.edit().putBoolean("wake_enabled", false).apply()
            context.stopService(Intent(context, WakeWordService::class.java))
        }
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
        context.stopService(Intent(context, WakeWordService::class.java))
        scope.cancel()
        socket?.cancel()
    }

    private fun failure(why: String) = buildJsonObject { put("ok", false); put("error", why) }
    private fun status(text: String) = prefs.edit().putString("status", text).apply()

    private companion object {
        const val CHANNEL = "bridge"
        val ACTIONS_WITH_IMAGE = setOf("phone.tap", "phone.swipe")
        const val NOTIFICATION_ID = 4711
    }
}
