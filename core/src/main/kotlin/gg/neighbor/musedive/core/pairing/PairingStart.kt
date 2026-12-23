// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.pairing

enum class PairingStart {
    INVALID, REQUEST, DENIED, START;

    companion object {
        fun pasted(text: CharSequence?): String? = text?.toString()?.trim()?.takeIf {
            PairingResponder.looksLikeSdkToken(it) && it.none { c -> c.isWhitespace() || c.isISOControl() }
        }

        // Recheck input after the permission dialog because a recreated activity loses the secret.
        fun decide(token: String, granted: Boolean, afterRequest: Boolean = false) = when {
            pasted(token) == null -> INVALID
            granted -> START
            afterRequest -> DENIED
            else -> REQUEST
        }
    }
}
