// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.pairing

import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.muse.MuseServerHosts
import gg.neighbor.musedive.core.muse.MuseVmSelector
import gg.neighbor.musedive.core.muse.string
import kotlinx.serialization.json.JsonObject

/**
 * Reads a `muse-pairing.json` made by the Mac pairing script (the same file format as MuseDive for iPhone).
 * Stricter than the iPhone's import: a host outside the protocol's server list is refused rather than silently
 * replaced, because a file pointing elsewhere was not made by the script. Errors never quote the file's values.
 */
object PairingFile {
    const val MAX_BYTES = 16 * 1024

    sealed class Result {
        data class Ok(val record: MusePairingRecord) : Result()
        data class Rejected(val reason: Reason, val field: String? = null) : Result()
    }

    enum class Reason { TOO_LARGE, NOT_JSON, MISSING_FIELD, HOST_NOT_ALLOWED }

    private val required = listOf("node_id", "access_token", "refresh_token")

    fun parse(bytes: ByteArray): Result {
        if (bytes.size > MAX_BYTES) return Result.Rejected(Reason.TOO_LARGE)
        val text = bytes.decodeToString().removePrefix("﻿").trim()
        val obj = MuseJson.parseObject(text) ?: return Result.Rejected(Reason.NOT_JSON)
        required.firstOrNull { obj.string(it).isNullOrEmpty() }?.let { return Result.Rejected(Reason.MISSING_FIELD, it) }
        hostProblem(obj)?.let { return Result.Rejected(Reason.HOST_NOT_ALLOWED, it) }
        val record = MusePairingRecord.fromJson(obj) ?: return Result.Rejected(Reason.MISSING_FIELD)
        return Result.Ok(record.copy(preferredVmId = MuseVmSelector.sanitizePreferredVm(record.preferredVmId)))
    }

    private fun hostProblem(obj: JsonObject): String? = when {
        !MuseServerHosts.apiAllowed(obj.string("api_url")) -> "api_url"
        !MuseServerHosts.apiAllowed(obj.string("api_url_v2")) -> "api_url_v2"
        !MuseServerHosts.noiseAllowed(obj.string("noise_host")) -> "noise_host"
        else -> null
    }
}
