// Portions translated from the Muse Gadget SDK (linux/src/musegadget/muse_api.py and ble_setup.py, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * What pairing yields: the gadget's node id and device tokens. The JSON keys are exactly those of the iPhone's
 * `muse-pairing.json`, so the Mac pairing script's file imports unchanged. [toString] never shows the tokens.
 */
data class MusePairingRecord(
    val nodeId: String,
    val accessToken: String,
    val refreshToken: String,
    val username: String = "",
    val apiUrl: String = "",
    val apiUrlV2: String = MuseBleConstants.DEFAULT_API_BASE,
    val noiseHost: String = MuseBleConstants.DEFAULT_NOISE_HOST,
    val preferredVmId: String = "",
    val sdkToken: String? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("node_id", JsonPrimitive(nodeId))
        put("access_token", JsonPrimitive(accessToken))
        put("refresh_token", JsonPrimitive(refreshToken))
        put("username", JsonPrimitive(username))
        put("api_url", JsonPrimitive(apiUrl))
        put("api_url_v2", JsonPrimitive(apiUrlV2))
        put("noise_host", JsonPrimitive(noiseHost))
        put("preferred_vm_id", JsonPrimitive(preferredVmId))
        sdkToken?.let { put("sdk_token", JsonPrimitive(it)) }
    }

    override fun toString(): String =
        "MusePairingRecord(nodeId=$nodeId, apiUrlV2=$apiUrlV2, noiseHost=$noiseHost, preferredVmId=$preferredVmId, tokens=<redacted>)"

    companion object {
        /**
         * Same rules as the Swift `Decodable`: the three required keys must be strings; an optional key that is
         * missing or of the wrong type takes its default.
         */
        fun fromJson(obj: JsonObject): MusePairingRecord? {
            val nodeId = obj.string("node_id") ?: return null
            val access = obj.string("access_token") ?: return null
            val refresh = obj.string("refresh_token") ?: return null
            return MusePairingRecord(
                nodeId = nodeId,
                accessToken = access,
                refreshToken = refresh,
                username = obj.string("username") ?: "",
                apiUrl = obj.string("api_url") ?: "",
                apiUrlV2 = obj.string("api_url_v2") ?: MuseBleConstants.DEFAULT_API_BASE,
                noiseHost = obj.string("noise_host") ?: MuseBleConstants.DEFAULT_NOISE_HOST,
                preferredVmId = obj.string("preferred_vm_id") ?: "",
                sdkToken = obj.string("sdk_token"),
            )
        }
    }
}

/** One VM from `/fetch_vms`. [toString] never shows the token. */
data class MuseVm(
    val vmId: String,
    val vmName: String,
    val vmUrl: String,
    val vmAuthToken: String,
    val isDefault: Boolean,
) {
    override fun toString(): String = "MuseVm(vmId=$vmId, vmName=$vmName, vmUrl=$vmUrl, isDefault=$isDefault)"
}

object MuseVmSelector {
    /**
     * The VM session id: `vm_id` if non-empty, else the first host label of `vm_url` (`wss://<id>.<domain>/`, ASCII
     * letters, digits and hyphens only). Matches the SDK's `vm-select-v1.json`.
     */
    fun sessionId(vm: MuseVm): String {
        if (vm.vmId.isNotEmpty()) return vm.vmId
        val scheme = vm.vmUrl.indexOf("://")
        if (scheme < 0) return ""
        val host = vm.vmUrl.substring(scheme + 3)
        val dot = host.indexOf('.')
        if (dot < 0) return ""
        val label = host.substring(0, dot)
        val ok = label.isNotEmpty() && label.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }
        return if (ok) label else ""
    }

    /** Preferred session id first, then the default VM, then the first usable one. */
    fun select(vms: List<MuseVm>, preferred: String): Pair<MuseVm, String>? {
        val valid = vms.mapNotNull { vm -> sessionId(vm).takeIf { it.isNotEmpty() }?.let { vm to it } }
        if (valid.isEmpty()) return null
        if (preferred.isNotEmpty()) valid.firstOrNull { it.second == preferred }?.let { return it }
        return valid.firstOrNull { it.first.isDefault } ?: valid.first()
    }

    /** Printable ASCII without spaces, at most 64 characters; anything else means "no preference". */
    fun sanitizePreferredVm(value: Any?): String {
        val str = value as? String ?: return ""
        if (str.isEmpty() || str.length > 64 || !str.all { it.code in 0x21..0x7E }) return ""
        return str
    }
}
