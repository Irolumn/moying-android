package com.moying.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import java.util.concurrent.Executors

/**
 * Rebuildable normalized library. Playback URLs and per-episode offsets stay in the portable
 * stores. Never use an earlier database generation to resurrect deleted or restored records.
 */
internal class WorkDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context, if (context is android.app.Application) "moying-works.db" else null, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE versions(
            source_id TEXT PRIMARY KEY NOT NULL, work_key TEXT NOT NULL,
            history_rank INTEGER NOT NULL, favorite_rank INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX versions_by_work ON versions(work_key)")
        db.execSQL("""CREATE VIEW works AS SELECT work_key,
            MIN(CASE WHEN history_rank >= 0 THEN history_rank END) AS recent,
            MIN(CASE WHEN favorite_rank >= 0 THEN favorite_rank END) AS saved
            FROM versions GROUP BY work_key""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Missing work index migration from $oldVersion to $newVersion")
    }

    private fun readRows(db: SQLiteDatabase): List<WorkVersion> =
        db.rawQuery("SELECT source_id, work_key, history_rank, favorite_rank FROM versions ORDER BY rowid", null)
            .use { c -> buildList {
                while (c.moveToNext()) add(WorkVersion(c.getString(0), c.getString(1), c.getInt(2), c.getInt(3)))
            } }

    private fun reconcile(rows: List<WorkVersion>): WorkIndex {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (readRows(db) != rows) {
                db.delete("versions", null, null)
                db.compileStatement("INSERT INTO versions VALUES(?, ?, ?, ?)").use { insert ->
                    for (row in rows) {
                        insert.bindString(1, row.id)
                        insert.bindString(2, row.work)
                        insert.bindLong(3, row.historyRank.toLong())
                        insert.bindLong(4, row.favoriteRank.toLong())
                        insert.executeInsert()
                    }
                }
            }
            val result = db.rawQuery("""SELECT v.source_id,v.work_key,
                CASE WHEN v.history_rank=w.recent THEN v.history_rank ELSE -1 END,
                CASE WHEN v.favorite_rank=w.saved THEN v.favorite_rank ELSE -1 END
                FROM versions v JOIN works w ON w.work_key=v.work_key ORDER BY v.rowid""", null)
                .use { c -> WorkIndex(buildList {
                    while (c.moveToNext()) add(WorkVersion(c.getString(0), c.getString(1), c.getInt(2), c.getInt(3)))
                }) }
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        private val worker = Executors.newSingleThreadExecutor()
        private var instance: WorkDatabase? = null

        // Only membership/rank changes enter SQLite. Position ticks use the small progress store.
        fun submit(context: Context, rows: List<WorkVersion>, publish: (WorkIndex) -> Unit) {
            worker.execute {
                try {
                    val app = context.applicationContext
                    // An isolated ContextWrapper must never replace the live application's library.
                    if (app is android.app.Application) {
                        val store = instance ?: WorkDatabase(app).also { instance = it }
                        publish(store.reconcile(rows))
                    } else {
                        WorkDatabase(app).use { publish(it.reconcile(rows)) }
                    }
                } catch (e: Exception) {
                    Log.w("Moying", "Using in-memory work index", e)
                }
            }
        }
    }
}
