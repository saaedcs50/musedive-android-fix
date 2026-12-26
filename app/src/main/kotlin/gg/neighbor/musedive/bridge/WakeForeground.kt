package gg.neighbor.musedive.bridge

import android.content.Context
import java.io.File

/**
 * Foreground package signal for the wake service. The accessibility service
 * (main process) writes the current foreground package to a plain file on
 * every window-state change; WakeWordService (:wake process) reads it.
 * A file, not SharedPreferences or a broadcast, for the same reason as
 * WakeDiag: prefs are cached per process, and starting a service in the
 * isolated process from the background is restricted. Only the package
 * name is stored — never window text or screen content.
 */
object WakeForeground {
    const val MUSE_PACKAGE = "com.facebook.aura"

    private fun file(context: Context) = File(context.filesDir, "wake-foreground.txt")

    @Synchronized
    fun write(context: Context, pkg: String) {
        runCatching { file(context).writeText(pkg) }
    }

    fun read(context: Context): String =
        runCatching { file(context).readText().trim() }.getOrDefault("")

    fun museInForeground(context: Context): Boolean = read(context) == MUSE_PACKAGE
}
