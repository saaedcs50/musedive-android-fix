// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive

import android.os.Build
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import gg.neighbor.musedive.a11y.AccessibilityPhone
import gg.neighbor.musedive.a11y.AndroidClock
import gg.neighbor.musedive.core.command.PhoneDispatcher
import gg.neighbor.musedive.core.link.GadgetConnection
import gg.neighbor.musedive.core.link.MuseEndpoints
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.debug.TestTargetActivity
import gg.neighbor.musedive.link.OkHttpMuseHttp
import gg.neighbor.musedive.link.OkHttpSockets
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class LinkRoundTripTest {
    private val host = "127.0.0.1:18556"
    private val client = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()

    private fun control(path: String, body: JsonObject? = null): JsonObject {
        val request = Request.Builder().url("http://$host/fake/$path")
        if (body != null) request.post(body.toString().toRequestBody())
        return client.newCall(request.build()).execute().use {
            check(it.isSuccessful) { "$path returned HTTP ${it.code}" }
            Json.parseToJsonElement(it.body.string()).jsonObject
        }
    }

    private fun invoke(name: String, params: JsonObject = buildJsonObject {}): JsonObject {
        val result = control("invoke", buildJsonObject {
            put("command", name)
            put("params", params)
        }).getValue("result").jsonObject
        assertEquals(name, JsonPrimitive(true), result["ok"])
        return result.getValue("payload").jsonObject
    }

    @Test
    fun museControlsTheTargetAcrossReconnect() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("fakeMuse") == "true")
        check(BuildConfig.DEBUG && Build.HARDWARE in setOf("ranchu", "goldfish"))
        AccessibilityCommandsTest.enableService()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dispatcher = PhoneDispatcher(AccessibilityPhone(context), AndroidClock)
        val pairing = control("reset", buildJsonObject {}).getValue("record").jsonObject
        val connection = GadgetConnection(
            requireNotNull(MusePairingRecord.fromJson(pairing)), OkHttpMuseHttp(), OkHttpSockets(),
            BuildConfig.VERSION_NAME, dispatcher::handle,
            endpoints = { MuseEndpoints("http://$host", "ws://$host") },
        )
        ActivityScenario.launch(TestTargetActivity::class.java).use { target ->
            runBlocking {
                val link = launch(Dispatchers.IO) { connection.run() }
                try {
                    control("registered?count=1&timeout_ms=20000")
                    val until = SystemClock.elapsedRealtime() + 10000
                    while (!invoke("phone.screen", buildJsonObject { put("include_image", false) })
                            .getValue("texts").toString().contains(TestTargetActivity.TITLE)) {
                        check(SystemClock.elapsedRealtime() < until) { "Target did not appear" }
                        delay(200)
                    }
                    invoke("phone.tap", buildJsonObject { put("label", "Press me") })
                    target.onActivity { assertEquals(1, it.presses) }
                    invoke("phone.type", buildJsonObject {
                        put("label", "Type here")
                        put("text", "Muse 日本語")
                    })
                    target.onActivity { assertEquals("Muse 日本語", it.field.text.toString()) }
                    val plan = invoke("phone.run", buildJsonObject {
                        put("plan", "ADVPILOT 1\nTAP Press me\nSEE Pressed 2\nEND")
                    })
                    assertEquals(JsonPrimitive("verified"), plan["outcome"])
                    control("hangup", buildJsonObject {})
                    control("registered?count=2&timeout_ms=20000")
                    val health = invoke("device.health")
                    assertEquals(JsonPrimitive("android"), health["platform"])
                    assertEquals(JsonPrimitive(true), health["accessibility_enabled"])
                    assertEquals(JsonPrimitive(true), health["ready"])
                } finally {
                    link.cancelAndJoin()
                    dispatcher.museGone()
                }
            }
        }
    }
}
