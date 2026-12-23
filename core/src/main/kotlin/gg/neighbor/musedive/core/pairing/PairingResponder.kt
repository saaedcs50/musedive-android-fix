// Portions adapted from the Muse Gadget SDK (linux/src/musegadget/ble_setup.py, commit 6a1630e; and
// linux/src/musegadget/data/ble_helper.swift from the unmerged pull request #702),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.pairing

import gg.neighbor.musedive.core.muse.MuseBleChunkAssembler
import gg.neighbor.musedive.core.muse.MuseBleConstants
import gg.neighbor.musedive.core.muse.MuseBleFraming
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.muse.MusePairingException
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.muse.MusePairingSession
import gg.neighbor.musedive.core.muse.MuseServerHosts
import gg.neighbor.musedive.core.muse.MuseVmSelector
import gg.neighbor.musedive.core.muse.P256KeyPair
import gg.neighbor.musedive.core.muse.string
import kotlin.random.Random
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The gadget's side of BLE setup with the Muse app on another device, as the Mac pairing script runs it, without
 * Bluetooth: feed it the RX writes, send what it returns on TX. When the Muse app provisions tokens it returns a
 * record; the app checks it against `/fetch_vms` and reports back with [verified].
 */
class PairingResponder(
    val session: MusePairingSession,
    private val sdkToken: String,
    private val deviceKey: () -> P256KeyPair = { P256KeyPair.generate() },
    private val deviceNonce: () -> ByteArray? = { null },
) {
    /** One message for TX: JSON goes out chunked; a bare status (before any session key) goes out raw. */
    sealed class Outgoing {
        data class Json(val message: JsonObject) : Outgoing()
        data class RawStatus(val status: String) : Outgoing()

        fun packets(mtu: Int): List<ByteArray> = when (this) {
            is Json -> MuseBleFraming.encodeChunks(MuseJson.sorted(message).encodeToByteArray(), mtu)
            is RawStatus -> listOf(status.encodeToByteArray())
        }
    }

    class Step(val outgoing: List<Outgoing>, val provisioned: MusePairingRecord? = null)

    private val assembler = MuseBleChunkAssembler()
    private var plaintextBlocked = false
    var completed = false
        private set

    /** One RX write; most writes are a chunk of a longer message and produce nothing yet. */
    fun receive(write: ByteArray): Step {
        val message = assembler.feed(write) ?: return Step(emptyList())
        val out = mutableListOf<Outgoing>()
        val record = handle(message, decrypted = false, out)
        return Step(out, record)
    }

    /** The app's `/fetch_vms` check of the provisioned tokens: `auth_ok`, or `error_auth_failed`. */
    fun verified(ok: Boolean): List<Outgoing> {
        if (ok) completed = true
        return listOf(status(if (ok) "auth_ok" else "error_auth_failed"))
    }

    fun storageFailed(): List<Outgoing> = listOf(status("error_storage"))

    /** The Muse app went away: start over, unless setup already finished. */
    fun disconnected() {
        if (completed) return
        assembler.reset()
        plaintextBlocked = false
        session.reset()
    }

    private fun handle(raw: ByteArray, decrypted: Boolean, out: MutableList<Outgoing>): MusePairingRecord? {
        val obj = MuseJson.parseObject(raw) ?: run { out += status("error_invalid_command"); return null }
        val action = obj.string("action") ?: ""
        when {
            !decrypted && action == "pairing_client_hello" -> try {
                out += Outgoing.Json(session.handleHello(obj, deviceKey(), deviceNonce()))
                plaintextBlocked = true
            } catch (e: MusePairingException) {
                out += status(e.status)
            }
            !decrypted && action == "pairing_encrypted" -> try {
                return handle(session.decrypt(obj).encodeToByteArray(), decrypted = true, out)
            } catch (e: MusePairingException) {
                out += status(e.status)
            }
            action == "get_device_info" -> out += Outgoing.Json(session.deviceInfo(networkReady = true))
            !decrypted && plaintextBlocked -> Unit
            !decrypted && action in SENSITIVE -> out += status("error_encryption_required")
            decrypted && action == "pairing_client_finished" ->
                out += status(if (session.handleClientFinished(obj)) "pairing_confirmed" else "error_pairing_decrypt")
            decrypted && action in SENSITIVE && !session.isConfirmed -> out += status("error_pairing_confirm_required")
            decrypted && action == "wifi_scan" -> encrypted(WIFI_SCAN_RESULT)?.let { out += it }
            decrypted && action == "provision_v2" -> return provision(obj, out)
            else -> out += status("error_unknown_action")
        }
        return null
    }

    private fun provision(cmd: JsonObject, out: MutableList<Outgoing>): MusePairingRecord? {
        fun str(key: String) = cmd.string(key) ?: ""
        if (cmd.string("ssid") == null || cmd.string("password") == null ||
            str("access_token").isEmpty() || str("refresh_token").isEmpty() || str("token_type") != "device"
        ) {
            out += status("error_missing_credentials")
            return null
        }
        val apiUrl = str("api_url")
        val apiUrlV2 = str("api_url_v2")
        val noiseHost = str("noise_host")
        if (!MuseServerHosts.apiAllowed(apiUrl) || !MuseServerHosts.apiAllowed(apiUrlV2) || !MuseServerHosts.noiseAllowed(noiseHost)) {
            out += status("error_invalid_host")
            return null
        }
        if (!session.markProvisioning()) {
            out += status("error_pairing_confirm_required")
            return null
        }
        // The phone is already online: report the Wi-Fi steps the Muse app waits for.
        out += status("wifi_connecting")
        out += status("wifi_connected")
        return MusePairingRecord(
            nodeId = session.nodeId,
            accessToken = str("access_token"),
            refreshToken = str("refresh_token"),
            username = str("username"),
            apiUrl = apiUrl,
            apiUrlV2 = apiUrlV2.ifEmpty { MuseBleConstants.DEFAULT_API_BASE },
            noiseHost = noiseHost.ifEmpty { MuseBleConstants.DEFAULT_NOISE_HOST },
            preferredVmId = MuseVmSelector.sanitizePreferredVm(cmd.string("preferred_vm_id")),
            sdkToken = sdkToken,
        )
    }

    private fun status(status: String): Outgoing =
        session.encryptStatus(status)?.let { Outgoing.Json(it) } ?: Outgoing.RawStatus(status)

    private fun encrypted(message: JsonObject): Outgoing? = session.encryptJson(MuseJson.sorted(message))?.let { Outgoing.Json(it) }

    companion object {
        val SENSITIVE = setOf("provision", "provision_v2", "wifi_scan", "ota", "device.ota", "unpair", "set_wifi", "set_auth")

        private val WIFI_SCAN_RESULT = buildJsonObject {
            put("type", JsonPrimitive("wifi_scan_result"))
            put("networks", JsonArray(listOf(buildJsonObject {
                put("ssid", JsonPrimitive("Use current connection"))
                put("rssi", JsonPrimitive(-40))
                put("secure", JsonPrimitive(false))
            })))
        }

        /**
         * A fresh identity for one pairing: a locally administered MAC `02:ad:70:xx:xx:xx`, `gadget-xxxxxx`, and the
         * app version as firmware version, as the Mac script makes them.
         */
        fun newSession(sdkToken: String, appVersion: String, random: Random = Random.Default): MusePairingSession {
            val hex6 = "%06x".format(random.nextInt(0x1000000))
            val mac = "02:ad:70:${hex6.substring(0, 2)}:${hex6.substring(2, 4)}:${hex6.substring(4, 6)}"
            return MusePairingSession("gadget-$hex6", "hatch-link:$mac", mac, appVersion, sdkToken)
        }

        /** An SDK token as the Muse developer settings show it; the value itself is never logged. */
        fun looksLikeSdkToken(text: String): Boolean = text.trim().let { it.startsWith("mgst_") && it.length >= 12 }
    }
}
