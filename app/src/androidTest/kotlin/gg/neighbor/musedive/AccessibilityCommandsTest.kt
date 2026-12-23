// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive

import android.app.UiAutomation
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import gg.neighbor.musedive.a11y.AccessibilityPhone
import gg.neighbor.musedive.a11y.AndroidClock
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import gg.neighbor.musedive.core.command.PhoneDispatcher
import gg.neighbor.musedive.debug.TestTargetActivity
import gg.neighbor.musedive.ui.MainActivity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The accessibility command layer on the emulator, end to end except Muse: the real service reads and acts on a
 * debug-only test screen through the same dispatcher Muse's calls go through. Emulator only, never a real phone.
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityCommandsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dispatcher = PhoneDispatcher(AccessibilityPhone(context), AndroidClock)
    private lateinit var scenario: ActivityScenario<TestTargetActivity>

    @Before
    fun openTarget() {
        scenario = ActivityScenario.launch(TestTargetActivity::class.java)
        waitFor("the test screen") { texts().contains(TestTargetActivity.TITLE) }
    }

    @After
    fun closeTarget() {
        scenario.close()
    }

    @Test
    fun readsTextsWithBoundsHintsAndHidesPasswords() {
        val payload = call("phone.screen", "include_image" to false, "upload" to false).payload()
        val texts = payload["texts"]!!.jsonArray.map { it.jsonObject }
        val button = texts.first { it.str("text").equals("Press me", ignoreCase = true) }
        assertTrue(button["x"]!!.jsonPrimitive.int in 1 until payload["width"]!!.jsonPrimitive.int)
        assertTrue(button["h"]!!.jsonPrimitive.int > 10)
        assertEquals(true, texts.first { it.str("text") == "Type here" }["hint"]?.jsonPrimitive?.boolean)
        assertEquals(true, texts.first { it.str("text") == "[password field]" }["password"]?.jsonPrimitive?.boolean)
    }

    @Test
    fun tapsByLabelAndByCoordinates() {
        val byLabel = call("phone.tap", "label" to "Press me")
        assertTrue(byLabel.toString(), byLabel.ok())
        assertEquals("click_action", byLabel.payload().str("via"))
        assertTrue(texts(byLabel).contains("Pressed 1"))

        val button = call("phone.screen", "include_image" to false).payload()["texts"]!!.jsonArray
            .map { it.jsonObject }.first { it.str("text").equals("Press me", ignoreCase = true) }
        val byPoint = call("phone.tap", "x" to button["x"]!!.jsonPrimitive.int, "y" to button["y"]!!.jsonPrimitive.int)
        assertEquals("gesture", byPoint.payload().str("via"))
        waitFor("the second press") { presses() == 2 }
    }

    @Test
    fun typesJapaneseAndEmojiThenSendsWithEnter() {
        val text = "こんにちは 😀 MuseDive"
        val result = call("phone.type", "label" to "Type here", "text" to text, "enter" to true)
        assertTrue(result.toString(), result.ok())
        assertEquals(true, result.payload()["committed"]!!.jsonPrimitive.boolean)
        assertEquals(true, result.payload()["enter_sent"]!!.jsonPrimitive.boolean)
        scenario.onActivity { assertEquals(text, it.field.text.toString()) }
        waitFor("the send action") { texts().contains("Sent: $text") }
    }

    @Test
    fun typesIntoPasswordFieldsWithoutEverReadingThem() {
        val result = call("phone.type", "label" to "[password field]", "text" to "hunter2")
        assertTrue(result.toString(), result.ok())
        scenario.onActivity { assertEquals("hunter2", it.password.text.toString()) }
        assertFalse(call("phone.screen", "include_image" to false).toString().contains("hunter2"))
    }

    @Test
    fun swipesKeysScreenshotsAndPlans() {
        assertTrue(call("phone.swipe", "direction" to "down").ok())
        assertTrue(call("phone.swipe", "direction" to "up").ok())
        val plan = call("phone.run", "plan" to "ADVPILOT 1\nTAP Press me\nSEE Pressed 1\nEND")
        assertTrue(plan.toString(), plan.ok())
        assertEquals("verified", plan.payload().str("outcome"))
        val shot = call("phone.screen", "upload" to false).payload()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            assertEquals("jpeg-base64", shot.str("format"))
            assertTrue(shot.str("data_base64")!!.length > 1000)
        }
        assertTrue(call("phone.key", "key" to "back").ok())
    }

    @Test
    fun opensAppsAndGoesHome() {
        val home = call("phone.home")
        assertTrue(home.toString(), home.ok())
        assertEquals("verified", home.payload().str("outcome"))
        val open = call("phone.open", "name" to "MuseDive")
        assertTrue(open.toString(), open.ok())
        assertEquals(context.packageName, open.payload().str("package"))
    }

    @Test
    fun mainScreenLaunchesAndIsReadable() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("the MuseDive screen") { texts().any { t -> t.contains("MuseDive") } }
        }
    }

    private fun presses(): Int {
        var n = 0
        scenario.onActivity { n = it.presses }
        return n
    }

    private fun call(command: String, vararg params: Pair<String, Any>): JsonObject = runBlocking {
        dispatcher.handle(command, JsonObject(params.associate { (k, v) ->
            k to when (v) {
                is String -> JsonPrimitive(v)
                is Number -> JsonPrimitive(v)
                is Boolean -> JsonPrimitive(v)
                else -> error("unsupported $v")
            }
        }))
    }

    private fun texts(): List<String> = texts(call("phone.screen", "include_image" to false))

    private fun texts(result: JsonObject): List<String> =
        result["payload"]?.jsonObject?.get("texts")?.jsonArray?.map { it.jsonObject.str("text").orEmpty() }.orEmpty()

    private fun JsonObject.ok() = this["ok"]!!.jsonPrimitive.boolean
    private fun JsonObject.payload() = this["payload"]!!.jsonObject
    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.content

    private fun waitFor(what: String, test: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 10_000
        while (!test()) {
            assertTrue("timed out waiting for $what", SystemClock.uptimeMillis() < until)
            SystemClock.sleep(200)
        }
    }

    companion object {
        /**
         * Turns the service on through the shell, keeping it running while the test's own UiAutomation is
         * connected (by default UiAutomation suppresses other accessibility services).
         */
        @BeforeClass
        @JvmStatic
        fun enableService() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val ui = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            val component = "${instrumentation.targetContext.packageName}/${PilotAccessibilityService::class.java.name}"
            shell(ui, "settings put secure enabled_accessibility_services $component")
            shell(ui, "settings put secure accessibility_enabled 1")
            val until = SystemClock.uptimeMillis() + 60_000
            while (PilotAccessibilityService.current == null && SystemClock.uptimeMillis() < until) SystemClock.sleep(200)
            assertNotNull("accessibility service did not connect", PilotAccessibilityService.current)
        }

        private fun shell(ui: UiAutomation, command: String) {
            ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).use { it.readBytes() }
        }
    }
}
