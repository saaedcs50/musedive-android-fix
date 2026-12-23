// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.link.LinkResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What the owner allows right now. */
data class OwnerPolicy(val paused: Boolean = false, val blockedPackages: Set<String> = emptySet()) {
    fun blocksAny(packages: Collection<String?>): Boolean = packages.any { it != null && it in blockedPackages }

    /**
     * With any app on [chosen] (the owner's own list), System UI panels count as blocked too: the notification shade
     * and popups show that app's messages and codes under System UI's package.
     */
    fun hidingPanels(chosen: Set<String>): OwnerPolicy =
        if (chosen.isEmpty()) this else copy(blockedPackages = blockedPackages + SYSTEM_PANEL)

    companion object {
        /** Stands in for a System UI window that is larger than a system bar. Not a real package name. */
        const val SYSTEM_PANEL = "system:panel"

        /** True for the shade, a heads-up popup and the like; false for the status and navigation bars. */
        fun isSystemPanel(packageName: String?, widthDp: Double, heightDp: Double, screenWidthDp: Double): Boolean =
            packageName == "com.android.systemui" && heightDp > MAX_BAR_DP && widthDp > screenWidthDp / 2

        private const val MAX_BAR_DP = 64.0
    }

    /** [snap] without anything of a blocked app: nothing at all when the active window is one. */
    fun readable(snap: ScreenSnapshot): ScreenSnapshot = when {
        snap.packageName in blockedPackages -> snap.copy(items = emptyList())
        snap.items.any { it.app in blockedPackages } -> snap.copy(items = snap.items.filter { it.app !in blockedPackages })
        else -> snap
    }
}

/**
 * The end of every action, as the iPhone's `actionResult`: wait for the screen to settle, then return its texts,
 * `settled` and, when known, `screen_changed`. A screen of a blocked app is never read.
 */
internal class ActionResults(
    private val phone: PhoneActions,
    private val clock: Clock,
    private val owner: () -> OwnerPolicy,
) {
    /** The screen as Muse may see it: nothing of an app the owner blocked. */
    suspend fun readable(): ScreenSnapshot? = phone.snapshot()?.let(owner()::readable)

    suspend fun signature(): Int? = readable()?.let(TreeSignature::of)

    suspend fun finish(
        startMs: Long,
        before: Int?,
        fields: Map<String, JsonElement> = emptyMap(),
        fixedMs: Long? = null,
        verified: Boolean = false,
        error: String? = null,
    ): JsonObject {
        val settled = if (fixedMs != null) {
            clock.sleep(fixedMs)
            clock.nowMs() - phone.lastEventMs() >= Settle.QUIET_MS
        } else {
            Settle.waitForQuiet(phone, clock, startMs, verified)
        }
        val snap = readable()
        val payload = LinkedHashMap(fields)
        payload["texts"] = ScreenItems.toJson(snap?.items.orEmpty())
        payload["settled"] = JsonPrimitive(settled)
        if (before != null && snap != null) payload["screen_changed"] = JsonPrimitive(TreeSignature.of(snap) != before)
        if (snap?.keyboardVisible == true) payload["keyboard_visible"] = JsonPrimitive(true)
        val body = JsonObject(payload)
        return if (error == null) LinkResult.ok(body) else LinkResult.error(error, body)
    }

    companion object {
        fun fail(message: String, payload: Map<String, JsonElement>? = null): JsonObject =
            LinkResult.error(message, payload?.let(::JsonObject))
    }
}
