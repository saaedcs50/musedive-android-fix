// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.context

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Local event queue. Raw events live at most 7 days, uploaded or not; the dedup key is unique
 * so reposts and accessibility storms collapse into one row.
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
            put("pkg", e.pkg); put("title", e.title); put("body", e.body)
            put("extra", e.extra); put("dedup", e.dedupKey)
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
                    pkg = c.getString(3), title = c.getString(4), body = c.getString(5),
                    extra = c.getString(6),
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
