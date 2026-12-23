// Portions translated from the Muse Gadget SDK (linux/src/musegadget/muse_api.py and link_client.py, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.GadgetIdentity
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.muse.MuseServerHosts
import gg.neighbor.musedive.core.muse.MuseVm
import gg.neighbor.musedive.core.muse.boolean
import gg.neighbor.musedive.core.muse.obj
import gg.neighbor.musedive.core.muse.string
import java.net.URLEncoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Requests and replies of the Muse REST API and the Noise endpoint, without any HTTP client. */
object MuseApi {
    fun userAgent(appVersion: String) = "musedive-android/$appVersion"

    fun fetchVmsRequest(record: MusePairingRecord, userAgent: String, apiRoot: String = MuseServerHosts.apiRoot(record.apiUrlV2)) = HttpRequest(
        method = "GET",
        url = "$apiRoot/fetch_vms",
        headers = listOf(
            "Authorization" to "Bearer ${record.accessToken}",
            "X-API-Version" to "1.0.0",
            "User-Agent" to userAgent,
        ),
    )

    /** VMs with a URL and a token; others are dropped. */
    fun parseVms(body: ByteArray): List<MuseVm>? {
        val list = MuseJson.parseObject(body)?.get("vm_list") as? JsonArray ?: return null
        return list.mapNotNull { entry ->
            val vm = entry as? JsonObject ?: return@mapNotNull null
            val url = vm.string("vm_ws_url") ?: vm.string("vm_url") ?: ""
            val token = vm.string("vm_auth_token") ?: ""
            if (url.isEmpty() || token.isEmpty()) return@mapNotNull null
            MuseVm(vm.string("vm_id") ?: "", vm.string("vm_name") ?: "", url, token, vm.boolean("default") ?: false)
        }
    }

    /** The refresh token is sent as `hatch_refresh:<raw>`, whatever prefix the stored one carries. */
    fun refreshRequest(record: MusePairingRecord, userAgent: String, apiRoot: String = MuseServerHosts.apiRoot(record.apiUrlV2)): HttpRequest {
        val raw = record.refreshToken.split(':').lastOrNull { it.isNotEmpty() } ?: record.refreshToken
        val body = buildJsonObject {
            put("device_id", JsonPrimitive(record.nodeId))
            record.sdkToken?.takeIf { it.isNotEmpty() }?.let { put("sdk_token", JsonPrimitive(it)) }
        }
        return HttpRequest(
            method = "POST",
            url = "$apiRoot/device_token/refresh",
            headers = listOf(
                "Authorization" to "Bearer hatch_refresh:$raw",
                "Content-Type" to "application/json",
                "User-Agent" to userAgent,
            ),
            body = MuseJson.sorted(body).encodeToByteArray(),
        )
    }

    /** The rotated (access, refresh) pair, from the top level or a `payload` object. */
    fun parseRefresh(body: ByteArray): Pair<String, String>? {
        val root = MuseJson.parseObject(body) ?: return null
        val fields = root.obj("payload") ?: root
        val access = fields.string("access_token")?.takeIf { it.isNotEmpty() } ?: return null
        val refresh = fields.string("refresh_token")?.takeIf { it.isNotEmpty() } ?: return null
        return access to refresh
    }

    fun noiseUrl(noiseHost: String, sessionId: String): String = noiseUrlAt("wss://$noiseHost", sessionId)

    /** [root] is a scheme and host, e.g. `wss://hatch.metaaivm.com`. */
    fun noiseUrlAt(root: String, sessionId: String): String = "$root/v1/noise?vm_id=" + URLEncoder.encode(sessionId, "UTF-8")

    fun noiseHeaders(vmAuthToken: String, userAgent: String) =
        listOf("Authorization" to "Bearer $vmAuthToken", "User-Agent" to userAgent)

    /**
     * `link.register` params. `platform: "linux"` is the value the iPhone port uses and Muse accepts; whether Muse
     * treats an Android gadget differently is untested (DESIGN.md, risk 3).
     */
    fun registerParams(nodeId: String, appVersion: String, commands: JsonObject = GadgetTools.commands) = buildJsonObject {
        put("node_id", JsonPrimitive(nodeId))
        put("display_name", JsonPrimitive(GadgetIdentity.DISPLAY_NAME))
        put("platform", JsonPrimitive("linux"))
        put("version", JsonPrimitive(appVersion))
        put("device_family", JsonPrimitive("gadget"))
        put("model_id", JsonPrimitive(GadgetIdentity.MODEL_ID))
        put("metadata", buildJsonObject { put("model_name", JsonPrimitive(GadgetIdentity.DISPLAY_NAME)) })
        put("is_wakeup_supported", JsonPrimitive(false))
        put("commands_v2", commands)
    }
}
