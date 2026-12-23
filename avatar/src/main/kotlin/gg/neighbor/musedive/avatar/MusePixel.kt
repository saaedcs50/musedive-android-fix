// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.avatar

import java.io.File

/**
 * The gadget's standard avatar renderer (`muse_pixel.c` of the Muse Gadget SDK, fetched at build time; see
 * avatar/README.md). Two instances: LIVE animates, STILL paints portraits without disturbing LIVE's colour blend.
 * When the build could not fetch the renderer, [available] is false and nothing is drawn.
 */
object MusePixel {
    const val SIZE = 64

    enum class Renderer { LIVE, STILL, OVERLAY }

    /** A desktop JVM (unit tests) has no APK libraries: the build passes a host-built copy in this property. */
    const val HOST_LIBRARY_PROPERTY = "musedive.avatar.hostLibrary"

    val available: Boolean by lazy { load() }

    /** One frame into [out] (SIZE × SIZE, ARGB, transparent background for OVERLAY). False when there is no renderer. */
    @Synchronized
    fun render(renderer: Renderer, pose: MusePose, out: IntArray): Boolean {
        require(out.size >= SIZE * SIZE)
        if (!available) return false
        nativeRender(
            renderer == Renderer.STILL, pose.mode.ordinal, pose.time, pose.modeTime, pose.level, pose.happy,
            pose.working, renderer == Renderer.OVERLAY, out,
        )
        return true
    }

    /** The mode's accent as 0xRRGGBB, the colour the gadget's lamp shows; null without the renderer. */
    fun accent(mode: MuseMode, working: Boolean): Int? =
        if (available) nativeAccent(mode.ordinal, working && mode == MuseMode.THINKING) else null

    private fun load(): Boolean = runCatching {
        val host = System.getProperty(HOST_LIBRARY_PROPERTY)
        if (host == null || System.getProperty("java.vm.name") == "Dalvik") {
            System.loadLibrary("musepixel")
        } else {
            // Each Robolectric sandbox has its own class loader, so they cannot share a loaded JNI file.
            val library = File(host)
            if (!library.isFile) return false
            val copy = File.createTempFile("musepixel-", "." + library.extension, library.parentFile)
            try {
                library.copyTo(copy, overwrite = true)
                System.load(copy.absolutePath)
            } finally {
                copy.delete()
            }
        }
        nativeAvailable()
    }.getOrDefault(false)

    @JvmStatic private external fun nativeAvailable(): Boolean

    @JvmStatic private external fun nativeRender(
        still: Boolean, mode: Int, time: Float, modeTime: Float, level: Float, happy: Float, working: Boolean,
        overlay: Boolean, out: IntArray,
    )

    @JvmStatic private external fun nativeAccent(mode: Int, working: Boolean): Int
}

/** Portraits per look, painted once. */
internal object MuseStills {
    private val cache = HashMap<Pair<MuseLook, Boolean>, IntArray>()

    @Synchronized
    fun frame(look: MuseLook, happy: Boolean): IntArray? {
        if (!MusePixel.available) return null
        val key = look.copy(level = null) to happy
        cache[key]?.let { return it }
        val pose = MusePose.still(look, if (happy) 1f else 0f)
        val out = IntArray(MusePixel.SIZE * MusePixel.SIZE)
        // The renderer blends its colours over time: 2.4 s of frames lets a portrait settle on its mode's palette.
        for (back in SETTLE_FRAMES downTo 0) {
            val shift = back * FRAME_S
            MusePixel.render(MusePixel.Renderer.STILL, pose.copy(time = pose.time - shift, modeTime = pose.modeTime - shift), out)
        }
        cache[key] = out
        return out
    }

    private const val SETTLE_FRAMES = 60
    private const val FRAME_S = 1f / MuseClock.FPS
}
