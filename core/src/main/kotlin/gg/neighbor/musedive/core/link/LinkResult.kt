// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.MuseControlFraming
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** `link.result` bodies, and the rule that keeps them inside Muse's 256 KiB control budget. */
object LinkResult {
    fun ok(payload: JsonObject): JsonObject = buildJsonObject {
        put("ok", JsonPrimitive(true))
        put("payload", payload)
    }

    fun error(message: String, payload: JsonObject? = null): JsonObject = buildJsonObject {
        put("ok", JsonPrimitive(false))
        put("error", JsonPrimitive(message))
        payload?.let { put("payload", it) }
    }

    /**
     * The message to send for [result]: as it is when it fits; without the inline image (`image_omitted`) when the
     * image is what made it too big; else an error, so Muse is never left waiting for a result that cannot be sent.
     */
    fun fitted(invokeId: String, result: JsonObject): JsonObject {
        val whole = addressed(invokeId, result)
        if (fits(whole)) return whole
        val payload = result["payload"] as? JsonObject
        if (payload != null && "data_base64" in payload) {
            val slim = JsonObject(payload - "data_base64" + ("image_omitted" to JsonPrimitive("exceeded_256kb_budget")))
            val trimmed = addressed(invokeId, JsonObject(result + ("payload" to slim)))
            if (fits(trimmed)) return trimmed
        }
        return addressed(invokeId, error("result exceeded the 256 KiB control budget"))
    }

    private fun addressed(invokeId: String, result: JsonObject) =
        JsonObject(result + mapOf("method" to JsonPrimitive("link.result"), "id" to JsonPrimitive(invokeId)))

    private fun fits(message: JsonObject) =
        MuseControlFraming.encode(message).size <= MuseControlFraming.MAX_CONTROL_MESSAGE_BYTES
}
