package dev.pulse.core.store

import dev.pulse.core.metrics.Bucket
import dev.pulse.core.metrics.Chunk
import dev.pulse.core.metrics.ChunkSink
import dev.pulse.core.metrics.HistoryPoint
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager

/**
 * SQLite history store implementing the schema in pulse-07. One connection, guarded by a lock:
 * the sampler writes on its own thread while the UI reads, and SQLite handles this well as long
 * as we do not interleave statements on the same connection.
 */
class SqliteStore(private val file: Path) : ChunkSink, AutoCloseable {

    private val lock = Any()
    private val conn: Connection

    init {
        Files.createDirectories(file.toAbsolutePath().parent)
        Class.forName("org.sqlite.JDBC")
        conn = DriverManager.getConnection("jdbc:sqlite:${file.toAbsolutePath()}")
        conn.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL")
            st.execute("PRAGMA synchronous=NORMAL")
            st.execute("PRAGMA busy_timeout=4000")
            st.execute("PRAGMA foreign_keys=ON")
        }
        migrate()
        ensureLocalOrigin()
    }

    private fun migrate() = synchronized(lock) {
        conn.createStatement().use { st ->
            st.executeUpdate(
                """CREATE TABLE IF NOT EXISTS schema_meta (
                    version INTEGER NOT NULL,
                    installed_at INTEGER NOT NULL,
                    last_migration_at INTEGER
                )"""
            )
            val version = st.executeQuery("SELECT COALESCE(MAX(version),0) FROM schema_meta").let {
                it.next(); it.getInt(1)
            }
            if (version < 1) {
                st.executeUpdate(
                    """CREATE TABLE IF NOT EXISTS series (
                        id INTEGER PRIMARY KEY,
                        key TEXT NOT NULL UNIQUE,
                        unit TEXT NOT NULL,
                        kind TEXT NOT NULL,
                        created_at INTEGER NOT NULL
                    )"""
                )
                st.executeUpdate(
                    """CREATE TABLE IF NOT EXISTS origin (
                        id TEXT PRIMARY KEY,
                        label TEXT NOT NULL,
                        first_seen INTEGER NOT NULL,
                        last_seen INTEGER NOT NULL
                    )"""
                )
                st.executeUpdate(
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
                st.executeUpdate("CREATE INDEX IF NOT EXISTS chunk_range ON chunk(origin, series_id, res, start_ts)")
                st.executeUpdate(
                    """CREATE TABLE IF NOT EXISTS annotation (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        at INTEGER NOT NULL,
                        label TEXT NOT NULL,
                        kind TEXT NOT NULL,
                        created_at INTEGER NOT NULL
                    )"""
                )
                st.executeUpdate(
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
                st.executeUpdate(
                    """CREATE TABLE IF NOT EXISTS alert_event (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        rule_id INTEGER NOT NULL REFERENCES alert_rule(id) ON DELETE CASCADE,
                        fired_at INTEGER NOT NULL,
                        cleared_at INTEGER,
                        peak_value REAL NOT NULL,
                        acknowledged INTEGER NOT NULL DEFAULT 0
                    )"""
                )
                st.executeUpdate(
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
                st.executeUpdate(
                    """CREATE TABLE IF NOT EXISTS spec_cache (
                        section TEXT NOT NULL PRIMARY KEY,
                        collected_at INTEGER NOT NULL,
                        payload_json TEXT NOT NULL
                    )"""
                )
                st.executeUpdate(
                    """CREATE TABLE IF NOT EXISTS setting (
                        key TEXT PRIMARY KEY,
                        value TEXT NOT NULL
                    )"""
                )
                val now = System.currentTimeMillis()
                st.executeUpdate("INSERT INTO schema_meta(version, installed_at) VALUES (1, $now)")
            }
        }
    }

    private fun ensureLocalOrigin() = synchronized(lock) {
        conn.prepareStatement(
            "INSERT OR IGNORE INTO origin(id,label,first_seen,last_seen) VALUES ('local','This device',?,?)"
        ).use { it.setLong(1, System.currentTimeMillis()); it.setLong(2, System.currentTimeMillis()); it.executeUpdate() }
    }

    fun seriesId(key: String, unit: String, kind: String): Long = synchronized(lock) {
        conn.prepareStatement("SELECT id FROM series WHERE key = ?").use { ps ->
            ps.setString(1, key)
            ps.executeQuery().use { rs -> if (rs.next()) return rs.getLong(1) }
        }
        conn.prepareStatement("INSERT INTO series(key,unit,kind,created_at) VALUES (?,?,?,?)").use { ps ->
            ps.setString(1, key); ps.setString(2, unit); ps.setString(3, kind)
            ps.setLong(4, System.currentTimeMillis()); ps.executeUpdate()
        }
        conn.prepareStatement("SELECT id FROM series WHERE key = ?").use { ps ->
            ps.setString(1, key)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else -1L }
        }
    }

    override fun write(chunk: Chunk) {
        if (chunk.count == 0) return
        synchronized(lock) {
            conn.autoCommit = false
            try {
                upsertOrigin(chunk.origin)
                val sid = seriesId(chunk.series, "", "")
                if (sid < 0) return
                conn.prepareStatement(
                    """INSERT INTO chunk(origin,series_id,res,start_ts,count,avg_blob,min_blob,max_blob)
                       VALUES (?,?,?,?,?,?,?,?)
                       ON CONFLICT(origin,series_id,res,start_ts) DO UPDATE SET
                         count=excluded.count, avg_blob=excluded.avg_blob,
                         min_blob=excluded.min_blob, max_blob=excluded.max_blob
                       WHERE excluded.count >= chunk.count"""
                ).use { ps ->
                    ps.setString(1, chunk.origin)
                    ps.setLong(2, sid)
                    ps.setInt(3, chunk.resSec)
                    ps.setLong(4, chunk.startTs)
                    ps.setInt(5, chunk.count)
                    ps.setBytes(6, floatsToBlob(chunk.avg))
                    ps.setBytes(7, floatsToBlob(chunk.min))
                    ps.setBytes(8, floatsToBlob(chunk.max))
                    ps.executeUpdate()
                }
                conn.commit()
            } catch (e: Exception) {
                conn.rollback()
                throw e
            } finally {
                conn.autoCommit = true
            }
        }
    }

    private fun upsertOrigin(origin: String) {
        val now = System.currentTimeMillis()
        conn.prepareStatement(
            """INSERT INTO origin(id,label,first_seen,last_seen) VALUES (?,?,?,?)
               ON CONFLICT(id) DO UPDATE SET last_seen=excluded.last_seen"""
        ).use { ps ->
            ps.setString(1, origin)
            ps.setString(2, if (origin == "local") "This device" else origin)
            ps.setLong(3, now); ps.setLong(4, now)
            ps.executeUpdate()
        }
    }

    fun readSeries(series: String, fromSec: Long, toSec: Long, res: Int, origin: String = "local"): List<Bucket> =
        synchronized(lock) {
            val sid = seriesId(series, "", "")
            if (sid < 0) return emptyList()
            val out = ArrayList<Bucket>()
            conn.prepareStatement(
                """SELECT start_ts,count,avg_blob,min_blob,max_blob FROM chunk
                   WHERE origin=? AND series_id=? AND res=? AND start_ts < ? AND start_ts + count*? > ?
                   ORDER BY start_ts"""
            ).use { ps ->
                ps.setString(1, origin); ps.setLong(2, sid); ps.setInt(3, res)
                ps.setLong(4, toSec); ps.setInt(5, res); ps.setLong(6, fromSec)
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        val start = rs.getLong(1)
                        val count = rs.getInt(2)
                        val avgs = blobToFloats(rs.getBytes(3))
                        val mins = blobToFloats(rs.getBytes(4))
                        val maxs = blobToFloats(rs.getBytes(5))
                        for (i in 0 until minOf(count, avgs.size)) {
                            if (avgs[i].isNaN()) continue
                            out += Bucket(start + i.toLong() * res, 1, avgs[i].toDouble(), mins[i].toDouble(), maxs[i].toDouble())
                        }
                    }
                }
            }
            out
        }

    fun readPoints(series: String, fromSec: Long, toSec: Long, res: Int, origin: String = "local"): List<HistoryPoint> =
        readSeries(series, fromSec, toSec, res, origin).map { HistoryPoint(it.startSec, it.avg, it.min, it.max, it.count) }

    fun availableResolutions(series: String): List<Int> = synchronized(lock) {
        val sid = seriesId(series, "", "")
        if (sid < 0) return emptyList()
        val out = ArrayList<Int>()
        conn.prepareStatement("SELECT DISTINCT res FROM chunk WHERE series_id=? ORDER BY res").use { ps ->
            ps.setLong(1, sid)
            ps.executeQuery().use { rs -> while (rs.next()) out += rs.getInt(1) }
        }
        out
    }

    fun bestResolution(spanSec: Long): Int = when {
        spanSec <= 3 * 3600 -> 10
        spanSec <= 3 * 86_400 -> 60
        else -> 900
    }

    fun prune(nowSec: Long) {
        val cut = mapOf(10 to nowSec - 24 * 3600L, 60 to nowSec - 7 * 86_400L, 900 to nowSec - 90 * 86_400L)
        synchronized(lock) {
            for ((res, before) in cut) {
                conn.prepareStatement("DELETE FROM chunk WHERE res=? AND start_ts < ?").use { ps ->
                    ps.setInt(1, res); ps.setLong(2, before); ps.executeUpdate()
                }
            }
            conn.createStatement().use { st -> st.execute("PRAGMA wal_checkpoint(TRUNCATE)") }
        }
    }

    /** Reconstruct stored chunks for export/sync without expanding to individual buckets. */
    fun exportChunks(fromSec: Long, toSec: Long, res: Int): List<Chunk> = synchronized(lock) {
        val out = ArrayList<Chunk>()
        conn.prepareStatement(
            """SELECT c.origin, s.key, c.start_ts, c.avg_blob, c.min_blob, c.max_blob
               FROM chunk c JOIN series s ON s.id = c.series_id
               WHERE c.res=? AND c.start_ts < ? AND c.start_ts + c.count*? > ?
               ORDER BY c.start_ts"""
        ).use { ps ->
            ps.setInt(1, res); ps.setLong(2, toSec); ps.setInt(3, res); ps.setLong(4, fromSec)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    out += Chunk(
                        rs.getString(1), rs.getString(2), res, rs.getLong(3),
                        blobToFloats(rs.getBytes(4)), blobToFloats(rs.getBytes(5)), blobToFloats(rs.getBytes(6))
                    )
                }
            }
        }
        out
    }

    fun originLabels(): Map<String, String> = synchronized(lock) {
        val out = HashMap<String, String>()
        conn.createStatement().use { st ->
            st.executeQuery("SELECT id,label FROM origin").use { rs -> while (rs.next()) out[rs.getString(1)] = rs.getString(2) }
        }
        out
    }

    fun stats(): StoreStats = synchronized(lock) {
        var chunks = 0L
        var series = 0
        conn.createStatement().use { st ->
            st.executeQuery("SELECT COUNT(*) FROM chunk").use { if (it.next()) chunks = it.getLong(1) }
            st.executeQuery("SELECT COUNT(*) FROM series").use { if (it.next()) series = it.getInt(1) }
        }
        StoreStats(chunks, series, if (Files.exists(file)) Files.size(file) else 0)
    }

    fun putSetting(key: String, value: String) = synchronized(lock) {
        conn.prepareStatement(
            "INSERT INTO setting(key,value) VALUES (?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value"
        ).use { ps -> ps.setString(1, key); ps.setString(2, value); ps.executeUpdate() }
    }

    fun getSetting(key: String, default: String? = null): String? = synchronized(lock) {
        conn.prepareStatement("SELECT value FROM setting WHERE key=?").use { ps ->
            ps.setString(1, key)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else default }
        }
    }

    fun putSpec(section: String, json: String) = synchronized(lock) {
        conn.prepareStatement(
            """INSERT INTO spec_cache(section,collected_at,payload_json) VALUES (?,?,?)
               ON CONFLICT(section) DO UPDATE SET collected_at=excluded.collected_at, payload_json=excluded.payload_json"""
        ).use { ps ->
            ps.setString(1, section); ps.setLong(2, System.currentTimeMillis()); ps.setString(3, json)
            ps.executeUpdate()
        }
    }

    fun getSpec(section: String): String? = synchronized(lock) {
        conn.prepareStatement("SELECT payload_json FROM spec_cache WHERE section=?").use { ps ->
            ps.setString(1, section)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }
    }

    fun addAnnotation(atSec: Long, label: String, kind: String = "user"): Long = synchronized(lock) {
        conn.prepareStatement("INSERT INTO annotation(at,label,kind,created_at) VALUES (?,?,?,?)").use { ps ->
            ps.setLong(1, atSec); ps.setString(2, label); ps.setString(3, kind)
            ps.setLong(4, System.currentTimeMillis()); ps.executeUpdate()
        }
        conn.createStatement().use { st ->
            st.executeQuery("SELECT last_insert_rowid()").use { rs -> if (rs.next()) rs.getLong(1) else -1 }
        }
    }

    fun annotations(fromSec: Long, toSec: Long): List<AnnotationRow> = synchronized(lock) {
        val out = ArrayList<AnnotationRow>()
        conn.prepareStatement("SELECT id,at,label,kind FROM annotation WHERE at BETWEEN ? AND ? ORDER BY at").use { ps ->
            ps.setLong(1, fromSec); ps.setLong(2, toSec)
            ps.executeQuery().use { rs ->
                while (rs.next()) out += AnnotationRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4))
            }
        }
        out
    }

    fun logAction(pid: Long, start: Long, name: String, action: String, result: String, elevated: Boolean) =
        synchronized(lock) {
            conn.prepareStatement(
                "INSERT INTO action_log(at,action,target_pid,target_start,target_name,result,elevated) VALUES (?,?,?,?,?,?,?)"
            ).use { ps ->
                ps.setLong(1, System.currentTimeMillis()); ps.setString(2, action); ps.setLong(3, pid)
                ps.setLong(4, start); ps.setString(5, name); ps.setString(6, result)
                ps.setInt(7, if (elevated) 1 else 0); ps.executeUpdate()
            }
        }

    fun recentActions(limit: Int = 50): List<ActionRow> = synchronized(lock) {
        val out = ArrayList<ActionRow>()
        conn.prepareStatement(
            "SELECT at,action,target_pid,target_name,result,elevated FROM action_log ORDER BY id DESC LIMIT ?"
        ).use { ps ->
            ps.setInt(1, limit)
            ps.executeQuery().use { rs ->
                while (rs.next()) out += ActionRow(
                    rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getInt(6) == 1
                )
            }
        }
        out
    }

    override fun close() {
        synchronized(lock) {
            try { conn.createStatement().use { it.execute("PRAGMA wal_checkpoint(TRUNCATE)") } } catch (_: Exception) {}
            runCatching { conn.close() }
        }
    }

    companion object {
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

data class StoreStats(val chunks: Long, val series: Int, val bytes: Long)
data class AnnotationRow(val id: Long, val atSec: Long, val label: String, val kind: String)
data class ActionRow(val atMs: Long, val action: String, val pid: Long, val name: String, val result: String, val elevated: Boolean)
