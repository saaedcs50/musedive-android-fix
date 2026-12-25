package gg.neighbor.musedive.bridge

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * Breadcrumb diagnostics for the wake service, which runs in the isolated
 * :wake process. SharedPreferences are cached per process, so a status the
 * service writes there is invisible to the Bridge screen in the main
 * process — that hid the real failure. A plain file in filesDir is shared
 * by both processes and survives a native crash, so the last line written
 * BEFORE a stage names exactly where the service died.
 */
object WakeDiag {
    private fun file(context: Context) = File(context.filesDir, "wake-diag.txt")

    /** Append a stage line and flush it to disk before the stage runs. */
    @Synchronized
    fun stage(context: Context, name: String) {
        runCatching {
            val f = file(context)
            if (f.length() > 8192) { // cap ~8 KB, keep the newest half
                val lines = f.readLines()
                f.writeText(lines.takeLast(lines.size / 2).joinToString("\n") + "\n")
            }
            FileOutputStream(f, true).use { out ->
                out.write("${System.currentTimeMillis()} $name\n".toByteArray())
                out.flush(); out.fd.sync()
            }
        }
    }

    /** Full report for the «تشخيص» button: why listening failed, no computer needed. */
    fun report(context: Context): String {
        val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)
        val lines = runCatching { file(context).readLines() }.getOrDefault(emptyList())
        return buildString {
            appendLine("MuseDive wake diagnosis")
            appendLine("time=${System.currentTimeMillis()}")
            appendLine("wake_enabled=${prefs.getBoolean("wake_enabled", false)}")
            appendLine("wake_listening(prefs, may be stale)=${prefs.getBoolean("wake_listening", false)}")
            appendLine("wake_status(prefs, may be stale)=${prefs.getString("wake_status", "-")}")
            appendLine("stopped=${prefs.getBoolean("stopped", false)}")
            appendLine("mic_permission=${context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED}")
            appendLine("--- wake.log (${lines.size} lines) ---")
            lines.forEach { appendLine(it) }
        }
    }

    /** Start a fresh diagnostic run (called when listening is switched on). */
    @Synchronized
    fun reset(context: Context) {
        runCatching { file(context).delete() }
        stage(context, "reset: listening requested")
    }

    /** Last lines plus heartbeat age, for the Bridge screen. */
    fun summary(context: Context): String {
        val lines = runCatching { file(context).readLines() }.getOrDefault(emptyList())
        if (lines.isEmpty()) return "تشخيص السمع: مفيش بيانات لسه."
        val last = lines.last()
        val ts = last.substringBefore(' ').toLongOrNull()
        val age = if (ts != null) " (من ${(System.currentTimeMillis() - ts) / 1000} ثانية)" else ""
        return "تشخيص السمع، آخر مرحلة$age:\n" + lines.takeLast(6).joinToString("\n") {
            it.substringAfter(' ')
        }
    }
}
