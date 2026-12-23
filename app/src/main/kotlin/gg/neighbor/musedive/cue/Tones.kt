// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.cue

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/** Short system tones: the start of listening and a finished job when no notification can be shown. */
object Tones {
    fun listen() = play(ToneGenerator.TONE_PROP_BEEP, 150)

    fun finished() = play(ToneGenerator.TONE_PROP_ACK, 200)

    private fun play(tone: Int, ms: Int) {
        runCatching {
            val generator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, VOLUME)
            generator.startTone(tone, ms)
            Handler(Looper.getMainLooper()).postDelayed({ generator.release() }, ms + 100L)
        }
    }

    /** 0–100; 60 is clearly audible without startling. */
    private const val VOLUME = 60
}
