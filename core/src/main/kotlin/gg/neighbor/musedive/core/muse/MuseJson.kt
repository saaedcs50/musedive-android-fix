// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** JSON as the Swift port handles it: dynamic objects, sorted keys on the way out, lenient reads of single fields. */
object MuseJson {
    private val json = Json

    /** Keys sorted at every level, like `JSONSerialization.sortedKeys`, so messages are stable and testable. */
    fun sorted(element: JsonElement): String = json.encodeToString(JsonElement.serializer(), sortKeys(element))

    fun parse(bytes: ByteArray): JsonElement? = parse(bytes.decodeToString())

    fun parse(text: String): JsonElement? = try {
        json.parseToJsonElement(text)
    } catch (e: Exception) {
        null
    }

    fun parseObject(bytes: ByteArray): JsonObject? = parse(bytes) as? JsonObject

    fun parseObject(text: String): JsonObject? = parse(text) as? JsonObject

    private fun sortKeys(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.entries.sortedBy { it.key }.associate { it.key to sortKeys(it.value) })
        is JsonArray -> JsonArray(element.map(::sortKeys))
        else -> element
    }
}

/** The value when it is a JSON string (not a number or boolean spelled as one). */
fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

fun JsonObject.boolean(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

/** A JSON number (not a string or boolean). */
fun JsonObject.number(key: String): Double? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString && it.booleanOrNull == null }?.doubleOrNull

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
