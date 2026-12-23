// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import java.util.Locale

sealed class KeyAction {
    data class Global(val action: GlobalAction) : KeyAction()
    data object Enter : KeyAction()
    data object Backspace : KeyAction()
    /** A key the input method sends (Android 13+), with a fallback where one exists. */
    data class Ime(val key: ImeKey) : KeyAction()
    data class Edit(val op: EditOp) : KeyAction()
}

enum class ImeKey { TAB, SPACE, UP, DOWN, LEFT, RIGHT }

enum class EditOp { SELECT_ALL, COPY, CUT, PASTE }

/** `phone.key` names as the iPhone takes them, mapped to what Android can press (DESIGN.md 6.4). */
object KeyMap {
    private val names: Map<String, KeyAction> = buildMap {
        listOf("enter", "return").forEach { put(it, KeyAction.Enter) }
        listOf("backspace", "delete").forEach { put(it, KeyAction.Backspace) }
        put("tab", KeyAction.Ime(ImeKey.TAB))
        put("space", KeyAction.Ime(ImeKey.SPACE))
        put("up", KeyAction.Ime(ImeKey.UP))
        put("down", KeyAction.Ime(ImeKey.DOWN))
        put("left", KeyAction.Ime(ImeKey.LEFT))
        put("right", KeyAction.Ime(ImeKey.RIGHT))
        listOf("cmd", "ctrl").forEach { mod ->
            put("$mod+a", KeyAction.Edit(EditOp.SELECT_ALL))
            put("$mod+c", KeyAction.Edit(EditOp.COPY))
            put("$mod+x", KeyAction.Edit(EditOp.CUT))
            put("$mod+v", KeyAction.Edit(EditOp.PASTE))
        }
        listOf("esc", "escape", "back").forEach { put(it, KeyAction.Global(GlobalAction.BACK)) }
        listOf("home", "cmd+h").forEach { put(it, KeyAction.Global(GlobalAction.HOME)) }
        listOf("recents", "app_switcher").forEach { put(it, KeyAction.Global(GlobalAction.RECENTS)) }
        put("notifications", KeyAction.Global(GlobalAction.NOTIFICATIONS))
        put("quick_settings", KeyAction.Global(GlobalAction.QUICK_SETTINGS))
        put("power", KeyAction.Global(GlobalAction.POWER_DIALOG))
        put("lock", KeyAction.Global(GlobalAction.LOCK_SCREEN))
        put("screenshot", KeyAction.Global(GlobalAction.TAKE_SCREENSHOT))
    }

    val supported: List<String> get() = names.keys.sorted()

    /** "Ctrl + A", "command+a" and "CMD+A" are the same key; null when Android has no such key. */
    fun resolve(name: String): KeyAction? = names[normalized(name)]

    fun unsupportedMessage(name: String) =
        "unsupported key on Android: $name (supported: ${supported.joinToString(", ")})"

    private fun normalized(name: String): String {
        val parts = name.lowercase(Locale.ROOT).split('+').map { it.trim() }.filter { it.isNotEmpty() }
        return parts.joinToString("+") { part ->
            when (part) {
                "command", "meta", "⌘" -> "cmd"
                "control", "ctl" -> "ctrl"
                else -> part
            }
        }
    }
}
