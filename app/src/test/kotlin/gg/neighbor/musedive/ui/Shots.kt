// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui

import android.animation.ValueAnimator
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import gg.neighbor.musedive.ui.theme.LocalPalette
import gg.neighbor.musedive.ui.theme.MuseDiveTheme

/**
 * Screens rendered on the JVM for people to look at (not compared against stored images):
 * app/build/scratch/roborazzi/<name>.png. Tests that use it run with
 * `@RunWith(RobolectricTestRunner::class) @GraphicsMode(NATIVE) @Config(qualifiers = Shots.PHONE)`; add
 * `@Config(qualifiers = "+ja")` or `"+night"` on a test for Japanese or dark.
 */
object Shots {
    /** A 411 × 914 dp phone (Pixel 7), the size the screens are designed for. */
    const val PHONE = "w411dp-h914dp-normal-long-notround-any-420dpi-keyshidden-nonav"

    /** Animations off, as with "Remove animations": the avatar holds a portrait and the screen goes idle. */
    fun holdStill() {
        // ValueAnimator.setDurationScale is hidden; it is what the developer option sets.
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 0f)
        check(!ValueAnimator.areAnimatorsEnabled())
    }
}

@OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
fun ComposeContentTestRule.shoot(name: String, content: @Composable () -> Unit) {
    Shots.holdStill()
    setContent {
        MuseDiveTheme {
            Box(Modifier.fillMaxSize().background(LocalPalette.current.paper)) { content() }
        }
    }
    onRoot().captureRoboImage(
        "build/scratch/roborazzi/$name.png",
        roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record),
    )
}
