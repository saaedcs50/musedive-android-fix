// Portions translated from the Muse Gadget SDK (linux/src/musegadget/pairing.py, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import java.util.Base64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** A pairing failure, carrying the status string the SDK sends back to the Muse app. */
class MusePairingException(val status: String) : Exception(status)

object MuseBase64Url {
    fun encode(data: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    /** Strict: unpadded URL-safe alphabet only, at most [maxChars]; anything else is an invalid hello. */
    fun decode(text: Any?, maxChars: Int = 4096): ByteArray {
        val s = text as? String
        val ok = s != null && s.isNotEmpty() && s.length <= maxChars && s.length % 4 != 1 &&
            s.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }
        if (!ok) throw MusePairingException("error_pairing_invalid_hello")
        return try {
            Base64.getUrlDecoder().decode(s)
        } catch (e: IllegalArgumentException) {
            throw MusePairingException("error_pairing_invalid_hello")
        }
    }
}

/**
 * Muse Gadget BLE pairing protocol v5 in community mode (`confirm_app`), the gadget's side: answers the Muse app's
 * hello, opens its encrypted records, and seals ours. Every failure resets the session.
 */
class MusePairingSession(
    val nodeId: String,
    val deviceId: String,
    val mac: String,
    firmwareVersion: String,
    private val sdkToken: String?,
) {
    enum class State { IDLE, WAIT_CLIENT_FINISHED, READY, PROVISIONING }

    val firmwareVersion: String = firmwareVersion.ifEmpty { "unknown" }

    var state = State.IDLE
        private set
    private var rxKey: ByteArray? = null
    private var txKey: ByteArray? = null
    private var sessionIdB64 = ""
    private var rxCounter = 0L
    private var txCounter = 0L

    val isConfirmed: Boolean get() = state == State.READY || state == State.PROVISIONING

    fun reset() {
        state = State.IDLE
        rxKey = null
        txKey = null
        sessionIdB64 = ""
        rxCounter = 0
        txCounter = 0
    }

    fun deviceInfo(networkReady: Boolean = true): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("device_info"))
        put("node_id", JsonPrimitive(nodeId))
        put("version", JsonPrimitive(firmwareVersion))
        put("device_id", JsonPrimitive(deviceId))
        put("mac", JsonPrimitive(mac))
        put("model", JsonPrimitive(MODEL))
        put("pairing_protocol", JsonPrimitive(VERSION))
        put("pairing_auth", JsonPrimitive(AUTH_COMMUNITY))
        put("pairing_auth_epoch", JsonPrimitive(0))
        put("pairing_policy", JsonPrimitive(POLICY_APP))
        put("build_sha", JsonPrimitive(""))
        put("network_ready", JsonPrimitive(networkReady))
    }

    /** `pairing_client_hello` → `pairing_ready`. [deviceKey] and [deviceNonce] are fixed only by test vectors. */
    fun handleHello(
        message: JsonObject,
        deviceKey: P256KeyPair = P256KeyPair.generate(),
        deviceNonce: ByteArray? = null,
    ): JsonObject {
        if (message.number("version") != VERSION.toDouble() ||
            message.string("pairing_auth") != AUTH_COMMUNITY ||
            message.string("pairing_policy") != POLICY_APP
        ) {
            throw MusePairingException("error_pairing_invalid_hello")
        }
        reset()
        val mobilePub: ByteArray
        val mobileNonce: ByteArray
        val shared: ByteArray
        try {
            mobilePub = MuseBase64Url.decode(message.string("mobile_pub"))
            mobileNonce = MuseBase64Url.decode(message.string("mobile_nonce"))
            if (mobilePub.size != 65 || mobilePub[0] != 0x04.toByte() || mobileNonce.size != 16) {
                throw MusePairingException("error_pairing_invalid_hello")
            }
            shared = deviceKey.agree(mobilePub)
        } catch (e: Exception) {
            reset()
            throw MusePairingException("error_pairing_invalid_hello")
        }
        val devicePub = deviceKey.publicKey
        val devNonce = deviceNonce ?: MuseCrypto.randomBytes(16)
        val transcript = buildTranscript(
            community = true, authEpoch = 0, policy = POLICY_APP,
            deviceId = deviceId, nodeId = nodeId, mac = mac, firmwareVersion = firmwareVersion,
            mobilePub = MuseBase64Url.encode(mobilePub), devicePub = MuseBase64Url.encode(devicePub),
            mobileNonce = MuseBase64Url.encode(mobileNonce), deviceNonce = MuseBase64Url.encode(devNonce),
        )
        val transcriptHash = MuseCrypto.sha256(transcript.encodeToByteArray())
        val keys = deriveSessionKeys(shared, mobileNonce, devNonce, transcriptHash)
        rxKey = keys.mobileTx
        txKey = keys.mobileRx
        sessionIdB64 = MuseBase64Url.encode(keys.sessionId)
        state = State.WAIT_CLIENT_FINISHED
        return buildJsonObject {
            put("type", JsonPrimitive("pairing_ready"))
            put("version", JsonPrimitive(VERSION))
            put("device_id", JsonPrimitive(deviceId))
            put("node_id", JsonPrimitive(nodeId))
            put("mac", JsonPrimitive(mac))
            put("model", JsonPrimitive(MODEL))
            put("firmware_version", JsonPrimitive(firmwareVersion))
            put("pairing_auth", JsonPrimitive(AUTH_COMMUNITY))
            put("pairing_auth_epoch", JsonPrimitive(0))
            put("pairing_policy", JsonPrimitive(POLICY_APP))
            put("device_pub", JsonPrimitive(MuseBase64Url.encode(devicePub)))
            put("device_nonce", JsonPrimitive(MuseBase64Url.encode(devNonce)))
            put("transcript_hash", JsonPrimitive(MuseBase64Url.encode(transcriptHash)))
            put("session_id", JsonPrimitive(sessionIdB64))
        }
    }

    /** Opens a `pairing_encrypted` record from the Muse app; counters must arrive in order from 0. */
    fun decrypt(envelope: JsonObject): String {
        val key = rxKey
        if (state == State.IDLE || key == null) {
            reset()
            throw MusePairingException("error_pairing_decrypt")
        }
        try {
            val counterText = envelope.string("counter")
            val counter = counterText?.takeIf { t -> t.isNotEmpty() && t.all { it in '0'..'9' } }?.toULongOrNull()
            if (envelope.string("session_id") != sessionIdB64 || counter == null || counter.toLong() != rxCounter) {
                throw MusePairingException("error_pairing_decrypt")
            }
            val ct = MuseBase64Url.decode(envelope.string("ciphertext"), maxChars = 16384)
            val tag = MuseBase64Url.decode(envelope.string("tag"))
            if (tag.size != 16) throw MusePairingException("error_pairing_decrypt")
            val nonce = recordNonce(0, rxCounter)
            val aad = recordAad(sessionIdB64, 0, rxCounter)
            val text = MuseCrypto.aesGcmOpen(key, nonce, ct + tag, aad).decodeToString(throwOnInvalidSequence = true)
            rxCounter++
            return text
        } catch (e: Exception) {
            reset()
            throw MusePairingException("error_pairing_decrypt")
        }
    }

    fun handleClientFinished(command: JsonObject): Boolean {
        if (command.size != 1 || command.string("action") != "pairing_client_finished" ||
            state != State.WAIT_CLIENT_FINISHED || rxCounter != 1L
        ) {
            reset()
            return false
        }
        state = State.READY
        return true
    }

    fun markProvisioning(): Boolean {
        if (state == State.READY) state = State.PROVISIONING
        return state == State.PROVISIONING
    }

    fun encryptJson(plaintext: String): JsonObject? {
        val key = txKey
        if (state == State.IDLE || key == null) return null
        val counter = txCounter
        val sealed = MuseCrypto.aesGcmSeal(key, recordNonce(1, counter), plaintext.encodeToByteArray(),
            recordAad(sessionIdB64, 1, counter))
        txCounter++
        return buildJsonObject {
            put("type", JsonPrimitive("pairing_encrypted"))
            put("session_id", JsonPrimitive(sessionIdB64))
            put("counter", JsonPrimitive(counter.toString()))
            put("ciphertext", JsonPrimitive(MuseBase64Url.encode(sealed.copyOfRange(0, sealed.size - 16))))
            put("tag", JsonPrimitive(MuseBase64Url.encode(sealed.copyOfRange(sealed.size - 16, sealed.size))))
        }
    }

    /** `pairing_confirmed` also hands the Muse app this gadget's SDK token. */
    fun encryptStatus(status: String): JsonObject? {
        val message = buildJsonObject {
            put("type", JsonPrimitive("status"))
            put("status", JsonPrimitive(status))
            if (!sdkToken.isNullOrEmpty() && status == "pairing_confirmed") put("sdk_token", JsonPrimitive(sdkToken))
        }
        return encryptJson(MuseJson.sorted(message))
    }

    class SessionKeys(val mobileTx: ByteArray, val mobileRx: ByteArray, val sessionId: ByteArray)

    companion object {
        const val VERSION = 5
        const val MODEL = "hatch_link"
        const val CIPHER_SUITE = "p256-hkdf-sha256-aes-gcm-v1"
        const val POLICY_APP = "confirm_app"
        const val POLICY_BUTTON = "confirm_press"
        const val AUTH_COMMUNITY = "none"
        const val AUTH_OFFICIAL = "fleet_ecdsa_p256_v1"
        const val RECORD_LABEL = "hatch-link ble setup v1"
        private val SESSION_ID_LABEL = "hatch-link session id v1".encodeToByteArray()

        fun buildTranscript(
            community: Boolean, authEpoch: Int, policy: String,
            deviceId: String, nodeId: String, mac: String, firmwareVersion: String,
            mobilePub: String, devicePub: String, mobileNonce: String, deviceNonce: String,
        ): String {
            val timeout = if (policy == POLICY_BUTTON) 60 else 0
            return listOf(
                "hatch-link-pairing-v$VERSION",
                "version=$VERSION",
                "initiator_role=mobile",
                "responder_role=link",
                "device_id=$deviceId",
                "node_id=$nodeId",
                "mac=$mac",
                "model=$MODEL",
                "firmware_version=$firmwareVersion",
                "selected_cipher_suite=$CIPHER_SUITE",
                "pairing_auth=${if (community) AUTH_COMMUNITY else AUTH_OFFICIAL}",
                "pairing_auth_epoch=$authEpoch",
                "pairing_policy=$policy",
                "confirm_timeout_seconds=$timeout",
                "mobile_pub=$mobilePub",
                "device_pub=$devicePub",
                "mobile_nonce=$mobileNonce",
                "device_nonce=$deviceNonce",
            ).joinToString("\n")
        }

        fun deriveSessionKeys(
            ecdhSecret: ByteArray, mobileNonce: ByteArray, deviceNonce: ByteArray, transcriptHash: ByteArray,
        ): SessionKeys {
            val salt = MuseCrypto.sha256(mobileNonce, deviceNonce, transcriptHash)
            val sessionSecret = MuseCrypto.hkdf(ecdhSecret, salt, RECORD_LABEL.encodeToByteArray(), 32)
            return SessionKeys(
                mobileTx = MuseCrypto.hkdfExpand(sessionSecret, "mobile->device".encodeToByteArray(), 32),
                mobileRx = MuseCrypto.hkdfExpand(sessionSecret, "device->mobile".encodeToByteArray(), 32),
                sessionId = MuseCrypto.sha256(SESSION_ID_LABEL, transcriptHash, ecdhSecret).copyOf(16),
            )
        }

        /** Direction byte (0 = mobile→device, 1 = device→mobile), three zeros, then the counter big-endian. */
        fun recordNonce(direction: Int, counter: Long): ByteArray =
            MuseCipherState.nonceIv(counter).also { it[0] = direction.toByte() }

        fun recordAad(sessionIdB64: String, direction: Int, counter: Long): ByteArray {
            val arrow = if (direction == 0) "m2d" else "d2m"
            return "$RECORD_LABEL|$sessionIdB64|$arrow|${counter.toULong()}".encodeToByteArray()
        }
    }
}
