package dev.pulse.android.store

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.pulse.core.metrics.Bucket
import dev.pulse.core.metrics.Chunk
import dev.pulse.core.metrics.HistoryPoint
import dev.pulse.core.store.ActionRow
import dev.pulse.core.store.AnnotationRow
import dev.pulse.core.store.Store
import dev.pulse.core.store.StoreStats
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Schema v1, executed the first time the database file is created.
 *
 * Top-level on purpose: the nested `Helper` that calls it has no outer store instance, and the
 * schema belongs to the database file rather than to any one store object. The DDL mirrors the
 * desktop `SqliteStore` schema (see the class KDoc); the ported parity test asserts that.
 */
private fun createSchema(db: SQLiteDatabase) {
    db.execSQL(
        """CREATE TABLE IF NOT EXISTS schema_meta (
            version INTEGER NOT NULL,
            installed_at INTEGER NOT NULL,
            last_migration_at INTEGER
        )"""
    )
    db.execSQL(
        """CREATE TABLE IF NOT EXISTS series (
            id INTEGER PRIMARY KEY,
            key TEXT NOT NULL UNIQUE,
            unit TEXT NOT NULL,
            kind TEXT NOT NULL,
            created_at INTEGER NOT NULL
        )"""
    )
    db.execSQL(
        """CREATE TABLE IF NOT EXISTS origin (
            id TEXT PRIMARY KEY,
            label TEXT NOT NULL,
            first_seen INTEGER NOT NULL,
            last_seen INTEGER NOT NULL
        )"""
    )
    db.execSQL(
        """CREATE TABLE IF NOT EXISTS chunk (
            origin TEXT NOT NULL REFERENCES origin(id) ON DELETE CASCADE,
            series_id INTEGER NOT NULL REFERENCES series(id) ON DELETE CASCADE,
            res INTEGER NOT NULL,
            start_ts INTEGER NOT NULL,
            count INTEGER NOT NULL,
            avg_blob BLOB NOT NULL,
            min_blob BLOB NOT NULL,
            max_blob BLOB NOT NULL,
            PRIMARY KEY (origin, series_id, res, start_ts)
        ) WITHOUT ROWID"""
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS chunk_range ON chunk(origin, series_id, res, start_ts)")
    db.execSQL(
        """CREATE TABLE IF NOT EXISTS annotation (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            at INTEGER NOT NULL,
            label TEXT NOT NULL,
            kind TEXT NOT NULL,
            created_at INTEGER NOT NULL
        )"""
    )
    db.execSQL(
        """CREATE TABLE IF NOT EXISTS alert_rule (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            series_key TEXT NOT NULL,
            comparator TEXT NOT NULL,
            threshold REAL NOT NULL,
            clear_threshold REAL,
            for_sec INTEGER NOT NULL DEFAULT 3,
            clear_sec INTEGER NOT NULL DEFAULT 30,
            severity TEXT NOT NULL,
            enabled INTEGER NOT NULL DEFAULT 1,
            quiet_from INTEGER,
            quiet_to INTEGER
        )"""
    )
    db.execSQL(
        """CREATE TABLE IF NOT EXISTS alert_event (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            rule_id INTEGER NOT NULL REFERENCES alert_rule(id) ON DELETE CASCADE,
            fired_at INTEGER NOT NULL,
            cleared_at INTEGER,
            peak_value REAL NOT NULL,
            acknowledged INTEGER NOT NULL DEFAULT 0
        )"""
    )
    db.execSQL(
        """CREATE TABLE IF NOT EXISTS action_log (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            at INTEGER NOT NULL,
            action TEXT NOT NULL,
            target_pid INTEGER NOT NULL,
            target_start INTEGER NOT NULL,
            target_name TEXT NOT NULL,
            result TEXT NOT NULL,
            elevated INTEGER NOT NULL DEFAULT 0
        )"""
    )
    db.execSQL(
        """CREATE TABLE IF NOT EXISTS spec_cache (
            section TEXT NOT NULL PRIMARY KEY,
            collected_at INTEGER NOT NULL,
            payload_json TEXT NOT NULL
        )"""
    )
    db.execSQL(
        """CREATE TABLE IF NOT EXISTS setting (
            key TEXT PRIMARY KEY,
            value TEXT NOT NULL
        )"""
    )
    db.execSQL("INSERT INTO schema_meta(version, installed_at) VALUES (1, ${System.currentTimeMillis()})")
}

/**
 * The `Store` contract from pulse-07, implemented over Android's own SQLite.
 *
 * The desktop uses `SqliteStore` in `:store-jdbc`; this is the same schema and the same query
 * semantics, written against `android.database.sqlite` because JDBC has no driver that ships in
 * an APK. Two deliberate differences from the JDBC version, both because this device may run an
 * older SQLite than the desktop does:
 *
 *  * no `ON CONFLICT ... DO UPDATE` (needs SQLite 3.24, which API 26 does not have) — writes use
 *    `INSERT OR REPLACE` or an explicit read-then-write inside a transaction instead;
 *  * no `PRAGMA wal_checkpoint` through `execSQL` on close unless it succeeds.
 *
 * Everything else — retention pyramid, blob encoding, "greater count wins" chunk upsert — is kept
 * identical so a bundle exported on Android can be read on the desktop and vice versa.
 */
class AndroidSqliteStore(context: Context) : Store {

    private val lock = Any()
    private val helper: Helper
    private var db: SQLiteDatabase? = null
    private val databaseFile: File

    private class Helper(context: Context) : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) = createSchema(db)
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // v1 is the first shipped schema; future migrations land here, never a DROP.
        }
    }

    init {
        databaseFile = context.getDatabasePath(DB_NAME)
        helper = Helper(context)
        synchronized(lock) {
            val open = helper.writableDatabase
            open.enableWriteAheadLogging()
            db = open
            ensureLocalOrigin(open)
        }
    }

    // ------------------------------------------------------------------ schema


    private fun ensureLocalOrigin(db: SQLiteDatabase) {
        db.execSQL(
            "INSERT OR IGNORE INTO origin(id,label,first_seen,last_seen) VALUES ('local','This device',?,?)",
            arrayOf(System.currentTimeMillis(), System.currentTimeMillis())
        )
    }

    // ------------------------------------------------------------------ helpers

    private fun requireDb(): SQLiteDatabase =
        db ?: throw IllegalStateException("store is closed")

    private fun seriesId(dbc: SQLiteDatabase, key: String, unit: String, kind: String): Long {
        dbc.rawQuery("SELECT id FROM series WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        val now = System.currentTimeMillis()
        val id = dbc.insertWithOnConflict(
            "series", null,
            android.content.ContentValues().apply {
                put("key", key); put("unit", unit); put("kind", kind); put("created_at", now)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
        if (id >= 0) return id
        dbc.rawQuery("SELECT id FROM series WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        return -1L
    }

    private fun upsertOrigin(dbc: SQLiteDatabase, origin: String) {
        val now = System.currentTimeMillis()
        dbc.insertWithOnConflict(
            "origin", null,
            android.content.ContentValues().apply {
                put("id", origin)
                put("label", if (origin == "local") "This device" else origin)
                put("first_seen", now)
                put("last_seen", now)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
        if (origin != "local") {
            dbc.execSQL("UPDATE origin SET last_seen = ? WHERE id = ?", arrayOf<Any?>(now, origin))
        }
    }

    // ------------------------------------------------------------------ ChunkSink

    override fun write(chunk: Chunk) {
        if (chunk.count == 0) return
        synchronized(lock) {
            val dbc = requireDb()
            dbc.beginTransaction()
            try {
                upsertOrigin(dbc, chunk.origin)
                val sid = seriesId(dbc, chunk.series, "", "")
                if (sid >= 0) {
                    var existingCount = -1
                    dbc.rawQuery(
                        "SELECT count FROM chunk WHERE origin=? AND series_id=? AND res=? AND start_ts=?",
                        arrayOf(chunk.origin, sid.toString(), chunk.resSec.toString(), chunk.startTs.toString())
                    ).use { c -> if (c.moveToFirst()) existingCount = c.getInt(0) }

                    val values = android.content.ContentValues().apply {
                        put("origin", chunk.origin)
                        put("series_id", sid)
                        put("res", chunk.resSec)
                        put("start_ts", chunk.startTs)
                        put("count", chunk.count)
                        put("avg_blob", floatsToBlob(chunk.avg))
                        put("min_blob", floatsToBlob(chunk.min))
                        put("max_blob", floatsToBlob(chunk.max))
                    }
                    if (existingCount < 0) {
                        dbc.insertWithOnConflict("chunk", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                    } else if (chunk.count >= existingCount) {
                        dbc.update(
                            "chunk", values,
                            "origin=? AND series_id=? AND res=? AND start_ts=?",
                            arrayOf(chunk.origin, sid.toString(), chunk.resSec.toString(), chunk.startTs.toString())
                        )
                    }
                }
                dbc.setTransactionSuccessful()
            } finally {
                dbc.endTransaction()
            }
        }
    }

    // ------------------------------------------------------------------ read

    override fun readSeries(series: String, fromSec: Long, toSec: Long, res: Int, origin: String): List<Bucket> =
        synchronized(lock) {
            val dbc = requireDb()
            val sid = seriesId(dbc, series, "", "")
            if (sid < 0) return emptyList()
            val out = ArrayList<Bucket>()
            dbc.rawQuery(
                // CAST on the window bounds: `rawQuery` binds every argument as TEXT, and the
                // comparison's right-hand side here is a bare parameter — SQLite applies the
                // column's INTEGER affinity to *columns*, not to `expression > parameter`, so
                // without the cast "120 > '0'" is false (text sorts after integers) and every
                // read returns nothing. The JDBC store binds setLong, which is why this only
                // bites the Android side; the ported test is what caught it.
                """SELECT start_ts,count,avg_blob,min_blob,max_blob FROM chunk
                   WHERE origin=? AND series_id=? AND res=?
                     AND start_ts < CAST(? AS INTEGER)
                     AND start_ts + count*? > CAST(? AS INTEGER)
                   ORDER BY start_ts""",
                arrayOf(origin, sid.toString(), res.toString(), toSec.toString(), res.toString(), fromSec.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val start = c.getLong(0)
                    val count = c.getInt(1)
                    val avgs = blobToFloats(c.getBlob(2))
                    val mins = blobToFloats(c.getBlob(3))
                    val maxs = blobToFloats(c.getBlob(4))
                    for (i in 0 until minOf(count, avgs.size)) {
                        if (avgs[i].isNaN()) continue
                        out += Bucket(start + i.toLong() * res, 1, avgs[i].toDouble(), mins[i].toDouble(), maxs[i].toDouble())
                    }
                }
            }
            out
        }

    override fun readPoints(series: String, fromSec: Long, toSec: Long, res: Int, origin: String): List<HistoryPoint> =
        readSeries(series, fromSec, toSec, res, origin).map { HistoryPoint(it.startSec, it.avg, it.min, it.max, it.count) }

    override fun availableResolutions(series: String): List<Int> = synchronized(lock) {
        val dbc = requireDb()
        val sid = seriesId(dbc, series, "", "")
        if (sid < 0) return emptyList()
        val out = ArrayList<Int>()
        dbc.rawQuery("SELECT DISTINCT res FROM chunk WHERE series_id=? ORDER BY res", arrayOf(sid.toString())).use { c ->
            while (c.moveToNext()) out += c.getInt(0)
        }
        out
    }

    override fun bestResolution(spanSec: Long): Int = when {
        spanSec <= 3 * 3600 -> 10
        spanSec <= 3 * 86_400 -> 60
        else -> 900
    }

    override fun prune(nowSec: Long) {
        val cut = mapOf(10 to nowSec - 24 * 3600L, 60 to nowSec - 7 * 86_400L, 900 to nowSec - 90 * 86_400L)
        synchronized(lock) {
            val dbc = requireDb()
            for ((res, before) in cut) {
                dbc.execSQL("DELETE FROM chunk WHERE res=? AND start_ts < ?", arrayOf<Any?>(res, before))
            }
        }
    }

    override fun exportChunks(fromSec: Long, toSec: Long, res: Int): List<Chunk> = synchronized(lock) {
        val dbc = requireDb()
        val out = ArrayList<Chunk>()
        dbc.rawQuery(
            """SELECT c.origin, s.key, c.start_ts, c.avg_blob, c.min_blob, c.max_blob
               FROM chunk c JOIN series s ON s.id = c.series_id
               WHERE c.res=? AND c.start_ts < CAST(? AS INTEGER) AND c.start_ts + c.count*? > CAST(? AS INTEGER)
               ORDER BY c.start_ts""",
            arrayOf(res.toString(), toSec.toString(), res.toString(), fromSec.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out += Chunk(
                    c.getString(0), c.getString(1), res, c.getLong(2),
                    blobToFloats(c.getBlob(3)), blobToFloats(c.getBlob(4)), blobToFloats(c.getBlob(5))
                )
            }
        }
        out
    }

    override fun originLabels(): Map<String, String> = synchronized(lock) {
        val out = HashMap<String, String>()
        requireDb().rawQuery("SELECT id,label FROM origin", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getString(1)
        }
        out
    }

    override fun stats(): StoreStats = synchronized(lock) {
        val dbc = requireDb()
        var chunks = 0L
        var series = 0
        dbc.rawQuery("SELECT COUNT(*) FROM chunk", null).use { c -> if (c.moveToFirst()) chunks = c.getLong(0) }
        dbc.rawQuery("SELECT COUNT(*) FROM series", null).use { c -> if (c.moveToFirst()) series = c.getInt(0) }
        StoreStats(chunks, series, databaseFile.length())
    }

    // ------------------------------------------------------------------ settings and spec cache

    override fun putSetting(key: String, value: String) {
        synchronized(lock) {
            requireDb().insertWithOnConflict(
                "setting", null,
                android.content.ContentValues().apply { put("key", key); put("value", value) },
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }
    }

    override fun getSetting(key: String, default: String?): String? = synchronized(lock) {
        requireDb().rawQuery("SELECT value FROM setting WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else default
        }
    }

    override fun putSpec(section: String, json: String) {
        synchronized(lock) {
            requireDb().insertWithOnConflict(
                "spec_cache", null,
                android.content.ContentValues().apply {
                    put("section", section)
                    put("collected_at", System.currentTimeMillis())
                    put("payload_json", json)
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }
    }

    override fun getSpec(section: String): String? = synchronized(lock) {
        requireDb().rawQuery("SELECT payload_json FROM spec_cache WHERE section = ?", arrayOf(section)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    // ------------------------------------------------------------------ annotations and audit

    override fun addAnnotation(atSec: Long, label: String, kind: String): Long = synchronized(lock) {
        val dbc = requireDb()
        val id = dbc.insertWithOnConflict(
            "annotation", null,
            android.content.ContentValues().apply {
                put("at", atSec); put("label", label); put("kind", kind)
                put("created_at", System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_NONE
        )
        id
    }

    override fun annotations(fromSec: Long, toSec: Long): List<AnnotationRow> = synchronized(lock) {
        val out = ArrayList<AnnotationRow>()
        requireDb().rawQuery(
            "SELECT id,at,label,kind FROM annotation WHERE at BETWEEN ? AND ? ORDER BY at",
            arrayOf(fromSec.toString(), toSec.toString())
        ).use { c ->
            while (c.moveToNext()) out += AnnotationRow(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3))
        }
        out
    }

    override fun logAction(pid: Long, start: Long, name: String, action: String, result: String, elevated: Boolean) {
        synchronized(lock) {
            requireDb().insertWithOnConflict(
                "action_log", null,
                android.content.ContentValues().apply {
                    put("at", System.currentTimeMillis())
                    put("action", action)
                    put("target_pid", pid)
                    put("target_start", start)
                    put("target_name", name)
                    put("result", result)
                    put("elevated", if (elevated) 1 else 0)
                },
                SQLiteDatabase.CONFLICT_NONE
            )
        }
    }

    override fun recentActions(limit: Int): List<ActionRow> = synchronized(lock) {
        val out = ArrayList<ActionRow>()
        requireDb().rawQuery(
            "SELECT at,action,target_pid,target_name,result,elevated FROM action_log ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) out += ActionRow(
                c.getLong(0), c.getString(1), c.getLong(2), c.getString(3), c.getString(4), c.getInt(5) == 1
            )
        }
        out
    }

    // ------------------------------------------------------------------ lifecycle

    override fun close() {
        synchronized(lock) {
            val dbc = db ?: return
            db = null
            runCatching { dbc.execSQL("PRAGMA wal_checkpoint(TRUNCATE)") }
            runCatching { helper.close() }
        }
    }

    companion object {
        const val DB_NAME = "pulse.db"
        const val DB_VERSION = 1

        fun floatsToBlob(values: FloatArray): ByteArray {
            val buf = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in values) buf.putFloat(v)
            return buf.array()
        }

        fun blobToFloats(bytes: ByteArray?): FloatArray {
            if (bytes == null) return FloatArray(0)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val out = FloatArray(bytes.size / 4)
            for (i in out.indices) out[i] = buf.getFloat()
            return out
        }
    }
}
