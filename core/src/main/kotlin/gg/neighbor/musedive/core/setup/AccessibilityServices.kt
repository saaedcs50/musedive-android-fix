// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.setup

/**
 * The `enabled_accessibility_services` secure setting: a colon-separated list of flattened component names.
 * Enabling MuseDive through Shizuku must add its component without dropping services the owner already uses.
 */
object AccessibilityServices {
    /** The setting value with [component] present, or null when it already is (nothing to write). */
    fun with(current: String?, component: String): String? {
        val existing = current.orEmpty().split(':').map { it.trim() }.filter { it.isNotEmpty() && it != "null" }
        if (component in existing) return null
        return (existing + component).joinToString(":")
    }

    /** A flattened component name (`package/class`) safe to hand to a shell command as one argument. */
    fun looksLikeComponent(text: String): Boolean =
        text.matches(Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.]+"))

    fun looksLikePackage(text: String): Boolean =
        text.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))
}
