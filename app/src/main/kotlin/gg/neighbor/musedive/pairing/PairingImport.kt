// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.pairing

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.pairing.PairingCheck
import gg.neighbor.musedive.core.pairing.PairingFile
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.link.OkHttpMuseHttp
import gg.neighbor.musedive.museDive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [PairingCheck.verify] over OkHttp with this build's version. */
suspend fun PairingCheck.verify(record: MusePairingRecord): PairingCheck.Result =
    verify(record, BuildConfig.VERSION_NAME, OkHttpMuseHttp())

/** QR codes and local files must pass the same host and registration checks. */
object PairingImport {
    sealed class Result {
        data class Paired(val vmName: String) : Result()
        data class Rejected(val reason: PairingFile.Reason) : Result()
        data object Storage : Result()
        data object Unreadable : Result()
        data object AuthFailed : Result()
        data object NoNetwork : Result()
    }

    suspend fun import(context: Context, uri: Uri): Result {
        val bytes = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(PairingFile.MAX_BYTES + 1) }
            }.getOrNull()
        } ?: return Result.Unreadable
        return importBytes(context, bytes)
    }

    suspend fun importBytes(context: Context, bytes: ByteArray, newOnly: Boolean = false): Result {
        val record = when (val parsed = PairingFile.parse(bytes)) {
            is PairingFile.Result.Ok -> parsed.record
            is PairingFile.Result.Rejected -> return Result.Rejected(parsed.reason)
        }
        val checked = PairingCheck.verify(record)
        // A refresh during the check already invalidated the file's tokens: keep the new ones even if the check failed.
        (if (checked is PairingCheck.Result.Ok) checked.record else checked.rotated)?.let {
            val store = context.museDive.pairing
            val saved = withContext(Dispatchers.IO) {
                try {
                    if (newOnly) store.saveNew(it) else {
                        store.save(it)
                        true
                    }
                } catch (_: java.security.GeneralSecurityException) {
                    false
                } catch (_: java.security.ProviderException) {
                    false
                }
            }
            if (!saved) return Result.Storage
            MuseLinkService.instance?.restartLink()
        }
        return when (checked) {
            is PairingCheck.Result.Ok -> Result.Paired(checked.vmName)
            is PairingCheck.Result.AuthFailed -> Result.AuthFailed
            is PairingCheck.Result.NoNetwork -> Result.NoNetwork
        }
    }

    /** The file holds the Muse keys in plain text; after import it should not stay on the phone. */
    suspend fun deleteSource(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (out.size() < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}
