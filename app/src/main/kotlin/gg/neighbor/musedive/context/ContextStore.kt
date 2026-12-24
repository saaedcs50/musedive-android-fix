// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.context

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local event queue. Raw events live at most 7 days, uploaded or not; the dedup key is unique
 * so reposts and accessibility storms collapse into one row. Title/body/extra are encrypted
 * at rest with an Android Keystore AES-GCM key (prefix "enc1:"); pre-test15 plaintext rows
 * still read back and age out within the 7-day retention.
 */
class ContextStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "context.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE events(
                id TEXT PRIMARY KEY,
                ts INTEGER NOT NULL,
                type TEXT NOT NULL,
                pkg TEXT,
                title TEXT,
                body TEXT,
                extra TEXT,
                dedup TEXT NOT NULL UNIQUE,
                uploaded INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL("CREATE INDEX events_pending ON events(uploaded, ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** Returns true when the event was new (not a duplicate inside the same minute). */
    @Synchronized
    fun insert(e: ContextEvent): Boolean {
        val db = writableDatabase
        prune(db, System.currentTimeMillis())
        val values = ContentValues().apply {
            put("id", e.id); put("ts", e.ts); put("type", e.type)
            put("pkg", e.pkg); put("title", encrypt(e.title)); put("body", encrypt(e.body))
            put("extra", encrypt(e.extra)); put("dedup", e.dedupKey)
        }
        return db.insertWithOnConflict("events", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    @Synchronized
    fun pending(limit: Int = ContextLogic.BATCH_LIMIT): List<ContextEvent> {
        val out = mutableListOf<ContextEvent>()
        readableDatabase.query(
            "events", arrayOf("id", "ts", "type", "pkg", "title", "body", "extra"),
            "uploaded=0", null, null, null, "ts ASC", limit.toString(),
        ).use { c ->
            while (c.moveToNext()) {
                out += ContextEvent(
                    id = c.getString(0), ts = c.getLong(1), type = c.getString(2),
                    pkg = c.getString(3), title = decrypt(c.getString(4)), body = decrypt(c.getString(5)),
                    extra = decrypt(c.getString(6)),
                )
            }
        }
        return ContextLogic.selectBatch(out, limit)
    }

    @Synchronized
    fun markUploaded(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val stmt = db.compileStatement("UPDATE events SET uploaded=1 WHERE id=?")
            for (id in ids) {
                stmt.bindString(1, id); stmt.executeUpdateDelete(); stmt.clearBindings()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun count(pendingOnly: Boolean): Int {
        val sql = if (pendingOnly) "SELECT COUNT(*) FROM events WHERE uploaded=0"
        else "SELECT COUNT(*) FROM events"
        readableDatabase.rawQuery(sql, null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun clear() {
        writableDatabase.delete("events", null, null)
    }

    @Synchronized
    fun prune(now: Long = System.currentTimeMillis()) = prune(writableDatabase, now)

    private fun prune(db: SQLiteDatabase, now: Long) {
        db.delete("events", "ts < ?", arrayOf(ContextLogic.retentionCutoff(now).toString()))
    }
}

private const val ENC_PREFIX = "enc1:"
private const val KEY_ALIAS = "musedive-context-db"

private fun secretKey(): SecretKey {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    gen.init(
        KeyGenParameterSpec.Builder(
            KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build(),
    )
    return gen.generateKey()
}

private fun encrypt(value: String?): String? {
    if (value == null) return null
    return runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val payload = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        ENC_PREFIX + Base64.encodeToString(payload, Base64.NO_WRAP)
    }.getOrNull() // never fall back to plaintext: an unencryptable event stores null text
}

private fun decrypt(value: String?): String? {
    if (value == null || !value.startsWith(ENC_PREFIX)) return value
    return runCatching {
        val payload = Base64.decode(value.removePrefix(ENC_PREFIX), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, payload, 0, 12))
        String(cipher.doFinal(payload, 12, payload.size - 12), Charsets.UTF_8)
    }.getOrNull()
}
