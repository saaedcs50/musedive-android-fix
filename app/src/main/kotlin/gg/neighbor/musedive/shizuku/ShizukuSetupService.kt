// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.shizuku

import android.os.Build
import androidx.annotation.Keep
import gg.neighbor.musedive.core.setup.AccessibilityServices
import java.util.concurrent.TimeUnit

/**
 * Runs inside Shizuku's process as the shell user (uid 2000, or root when Shizuku was started that way).
 *
 * It exists so setup does not depend on the owner finding every Settings switch: the accessibility service,
 * the runtime permissions and the battery whitelist are applied in one tap. The command list is fixed and
 * takes no caller-supplied command; package and component arguments are validated before use, and every
 * command is executed as an argument list, never through a shell string.
 */
@Keep
class ShizukuSetupService : IShizukuSetupService.Stub() {
    override fun destroy() {
        System.exit(0)
    }

    override fun setup(packageName: String?, accessibilityComponent: String?): String {
        val pkg = packageName.orEmpty()
        val component = accessibilityComponent.orEmpty()
        if (!AccessibilityServices.looksLikePackage(pkg) || !AccessibilityServices.looksLikeComponent(component)) {
            return "arguments=fail"
        }
        val results = mutableListOf<Pair<String, Boolean>>()
        results += "accessibility" to enableAccessibility(component)
        results += "restricted" to run("appops", "set", pkg, "ACCESS_RESTRICTED_SETTINGS", "allow")
        results += "microphone" to grant(pkg, "android.permission.RECORD_AUDIO")
        if (Build.VERSION.SDK_INT >= 33) {
            results += "notifications" to grant(pkg, "android.permission.POST_NOTIFICATIONS")
        }
        if (Build.VERSION.SDK_INT >= 31) {
            results += "bluetooth_advertise" to grant(pkg, "android.permission.BLUETOOTH_ADVERTISE")
            results += "bluetooth_connect" to grant(pkg, "android.permission.BLUETOOTH_CONNECT")
        }
        results += "battery" to run("dumpsys", "deviceidle", "whitelist", "+$pkg")
        results += "background" to run("appops", "set", pkg, "RUN_ANY_IN_BACKGROUND", "allow")
        return results.joinToString(";") { (name, ok) -> "$name=${if (ok) "ok" else "fail"}" }
    }

    private fun enableAccessibility(component: String): Boolean {
        val current = capture("settings", "get", "secure", "enabled_accessibility_services")
        val merged = AccessibilityServices.with(current, component)
        if (merged != null && !run("settings", "put", "secure", "enabled_accessibility_services", merged)) {
            return false
        }
        return run("settings", "put", "secure", "accessibility_enabled", "1")
    }

    private fun grant(pkg: String, permission: String): Boolean = run("pm", "grant", pkg, permission)

    private fun run(vararg command: String): Boolean = capture(*command) != null

    /** The command's trimmed stdout on success, null on failure or timeout. Output is never logged. */
    private fun capture(vararg command: String): String? = try {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return null
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        if (process.exitValue() == 0) output.trim() else null
    } catch (_: Exception) {
        null
    }
}
