// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive

import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import gg.neighbor.musedive.a11y.CursorMotion
import gg.neighbor.musedive.a11y.DisplayInfo
import gg.neighbor.musedive.a11y.GestureDriver
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import gg.neighbor.musedive.core.command.TapKind
import gg.neighbor.musedive.debug.TestTargetActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CursorTest {
    @Test fun edgeTapRestoresAndLongPressHidesWithoutTalking() {
        AccessibilityCommandsTest.enableService()
        val inst = InstrumentationRegistry.getInstrumentation()
        val service = checkNotNull(PilotAccessibilityService.current)
        val prefs = service.museDive.prefs
        val original = prefs.showAvatar.value
        val idle = gg.neighbor.musedive.core.cue.TalkPhase.IDLE
        lateinit var face: gg.neighbor.musedive.a11y.MuseCompanion
        fun touch(action: Int, x: Float) = inst.runOnMainSync {
            val now = SystemClock.uptimeMillis()
            val e = android.view.MotionEvent.obtain(now, now, action, x, 40f, 0)
            face.dispatchTouchEvent(e)
            e.recycle()
        }
        inst.runOnMainSync {
            prefs.setAvatar(true)
            face = gg.neighbor.musedive.a11y.MuseCompanion(service)
            face.update(true, true, idle, false)
        }
        try {
            SystemClock.sleep(300)
            val normal = face.width
            touch(0, 20f)
            touch(2, 1200f)
            touch(1, 1200f)
            SystemClock.sleep(300)
            assertTrue(face.width in 1 until normal)
            touch(0, 30f)
            touch(1, 30f)
            SystemClock.sleep(300)
            assertEquals(normal, face.width)
            touch(0, 30f)
            SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout() + 300L)
            touch(1, 30f)
            assertFalse(prefs.showAvatar.value)
            assertEquals(idle, service.museDive.status.talk.value)
            assertFalse(gg.neighbor.musedive.link.MuseLinkService.running.value)
        } finally {
            inst.runOnMainSync { face.hide(); prefs.setAvatar(original) }
        }
    }

    @Test fun companionExpandsForShortcutAndLetsWorkThrough() {
        AccessibilityCommandsTest.enableService()
        val inst = InstrumentationRegistry.getInstrumentation()
        val service = checkNotNull(PilotAccessibilityService.current)
        ActivityScenario.launch(TestTargetActivity::class.java).use {
            lateinit var face: gg.neighbor.musedive.a11y.MuseCompanion
            inst.runOnMainSync {
                face = gg.neighbor.musedive.a11y.MuseCompanion(service)
                face.update(true, false, gg.neighbor.musedive.core.cue.TalkPhase.IDLE, false)
                assertFalse(face.isAttachedToWindow)
                face.update(true, true, gg.neighbor.musedive.core.cue.TalkPhase.IDLE, false)
            }
            try {
                SystemClock.sleep(450)
                val small = face.width
                assertEquals((84 * face.resources.displayMetrics.density).toInt(), small)
                inst.runOnMainSync {
                    val frame = Bitmap.createBitmap(small, small, Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(frame)
                    repeat(3) {
                        frame.eraseColor(Color.TRANSPARENT)
                        face.draw(canvas)
                        assertEquals(255, Color.alpha(frame.getPixel(small / 2, small / 2)))
                        assertEquals(0, Color.alpha(frame.getPixel(0, 0)))
                    }
                    frame.recycle()
                    face.update(true, false, gg.neighbor.musedive.core.cue.TalkPhase.LISTENING, true)
                }
                SystemClock.sleep(650)
                assertTrue(face.width > small)
                assertTrue((face.layoutParams as android.view.WindowManager.LayoutParams).flags and
                    android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
                inst.runOnMainSync {
                    face.update(false, true, gg.neighbor.musedive.core.cue.TalkPhase.LISTENING, false)
                    assertFalse(face.isAttachedToWindow)
                }
            } finally { inst.runOnMainSync { face.hide() } }
        }
    }

    @Test fun motionFollowsSwipeAndFadesAfterRelease() {
        val swipe = CursorMotion(0, 20f, 30f, 120f, 230f, 400, 400)
        assertEquals(70f, swipe.x(200), 0.01f)
        assertEquals(130f, swipe.y(200), 0.01f)
        assertEquals(230f, swipe.y(800), 0.01f)
        assertEquals(1f, swipe.opacity(400), 0f)
        assertEquals(0f, swipe.opacity(1600), 0f)
        val hold = CursorMotion(0, 0f, 0f, 40f, 40f, 120, 2000)
        assertEquals(40f, hold.x(130), 0f)
        assertEquals(1f, hold.opacity(1900), 0f)
    }

    @Test fun cursorIsVisiblePassesTouchesAndDisappears() = runBlocking<Unit> {
        AccessibilityCommandsTest.enableService()
        val inst = InstrumentationRegistry.getInstrumentation()
        val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val service = checkNotNull(PilotAccessibilityService.current)
        val display = DisplayInfo(service)
        val density = display.density()
        val on = GestureDriver(service, display)
        val off = GestureDriver(service, display, null)
        ActivityScenario.launch(TestTargetActivity::class.java).use { scenario ->
            inst.waitForIdleSync()
            val pos = IntArray(2)
            scenario.onActivity {
                val button = it.window.decorView.pressButton()
                button.getLocationOnScreen(pos)
                pos[0] += button.width / 2
                pos[1] += button.height / 2
            }
            val x = pos[0].toDouble() / density
            val y = pos[1].toDouble() / density
            fun orange(): Int {
                val shot = checkNotNull(ui.takeScreenshot())
                val bitmap = shot.copy(Bitmap.Config.ARGB_8888, false)
                shot.recycle()
                val count = (2..20).count { offset ->
                    val c = bitmap.getPixel(pos[0] + (offset * density * .5).toInt(), pos[1] + (offset * density).toInt())
                    Color.red(c) > 200 && Color.green(c) in 45..145 && Color.blue(c) < 100
                }
                bitmap.recycle()
                return count
            }
            val before = orange()
            assertEquals("gesture", on.tap(x, y, TapKind.Single, null))
            SystemClock.sleep(130)
            assertTrue("orange pointer at the button", orange() > before + 4)
            assertEquals("gesture", on.tap(x, y, TapKind.Single, null))
            SystemClock.sleep(1200)
            assertEquals(before, orange())
            scenario.onActivity { assertEquals(2, it.presses) }

            assertTrue(on.swipe(x, y, x, y + 90, 350))
            SystemClock.sleep(100)
            val startY = pos[1]
            pos[1] += (90 * density).toInt()
            assertTrue("swipe ends at the finger", orange() > before + 4)
            pos[1] = startY
            SystemClock.sleep(850)

            // Interleave matched trials so emulator warmup does not favor the second group.
            val samples = listOf(mutableListOf<Long>(), mutableListOf<Long>())
            repeat(12) { round ->
                for (index in listOf(round % 2, 1 - round % 2)) {
                    val driver = if (index == 0) off else on
                    val start = SystemClock.elapsedRealtimeNanos()
                    assertEquals("gesture", driver.tap(x, y, TapKind.Single, null))
                    samples[index] += (SystemClock.elapsedRealtimeNanos() - start) / 1000
                    SystemClock.sleep(850)
                }
            }
            inst.waitForIdleSync()
            scenario.onActivity { assertEquals(26, it.presses) }
            android.util.Log.i("MuseCursorTest", "tap_us off=${samples[0]} on=${samples[1]}")
        }
    }

    private fun android.view.View.pressButton(): Button {
        val matches = arrayListOf<android.view.View>()
        findViewsWithText(matches, "Press me", android.view.View.FIND_VIEWS_WITH_TEXT)
        return matches.filterIsInstance<Button>().single()
    }
}
