package dev.pulse.android.store

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.pulse.core.metrics.Chunk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The `Store` contract, run against Android's own SQLite.
 *
 * This is the port of `store-jdbc`'s `StorageAndTransferTest`: same schema, same assertions, same
 * expectations — because the whole point of duplicating the DDL in the Android module (rather
 * than depending on `:store-jdbc`, which has no Android driver) is that a bundle exported here can
 * be read on the desktop. If these ever diverge from the JDBC tests, the two stores have drifted
 * and a sync between a phone and a laptop would silently lose history.
 *
 * Robolectric gives a real `Context` and a real SQLite implementation on the JVM, so this is a
 * genuine database test, not a mock of one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidSqliteStoreTest {

    private lateinit var store: AndroidSqliteStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // A fresh database per test: SQLiteOpenHelper caches by name, so the delete is what makes
        // the second test a second test rather than a rerun of the first.
        context.deleteDatabase(AndroidSqliteStore.DB_NAME)
        store = AndroidSqliteStore(context)
    }

    @After
    fun tearDown() {
        store.close()
        runCatching {
            ApplicationProvider.getApplicationContext<Context>().deleteDatabase(AndroidSqliteStore.DB_NAME)
        }
    }

    private fun chunk(
        series: String = "cpu.total.pct",
        start: Long = 0,
        values: FloatArray = floatArrayOf(1f, 2f, 3f)
    ) = Chunk(
        "local", series, 60, start, values,
        values.map { it - 0.5f }.toFloatArray(),
        values.map { it + 0.5f }.toFloatArray()
    )

    @Test
    fun `round trip and the richer copy wins`() {
        store.write(chunk(values = floatArrayOf(1f, 2f)))
        assertEquals(2, store.readSeries("cpu.total.pct", 0, 1000, 60).size)

        store.write(chunk(values = floatArrayOf(1f, 2f, 3f)))
        assertEquals(3, store.readSeries("cpu.total.pct", 0, 1000, 60).size)

        // A smaller re-write of the same window must not shrink what is on disk.
        store.write(chunk(values = floatArrayOf(9f)))
        val buckets = store.readSeries("cpu.total.pct", 0, 1000, 60)
        assertEquals(3, buckets.size)
        assertEquals(1.0, buckets[0].avg, 0.001)
        assertEquals(0.5, buckets[0].min, 0.001)
        assertEquals(1.5, buckets[0].max, 0.001)
    }

    @Test
    fun `prune follows the retention pyramid`() {
        // 10 s chunks live 24 h; this one is ancient, so prune must remove it.
        store.write(Chunk("local", "mem.used.bytes", 10, 0, floatArrayOf(1f), floatArrayOf(1f), floatArrayOf(1f)))
        assertEquals(1, store.readSeries("mem.used.bytes", 0, 100, 10).size)
        store.prune(2_000_000)
        assertEquals(0, store.readSeries("mem.used.bytes", 0, 100, 10).size)
    }

    @Test
    fun `resolution choice matches the desktop for the same span`() {
        assertEquals(10, store.bestResolution(3600))       // 1 h -> 10 s
        assertEquals(60, store.bestResolution(2 * 86_400)) // 2 d -> 60 s
        assertEquals(900, store.bestResolution(40 * 86_400)) // 40 d -> 900 s
    }

    @Test
    fun `settings and spec cache round trip`() {
        store.putSetting("android.monitor_when_closed", "0")
        assertEquals("0", store.getSetting("android.monitor_when_closed"))
        assertEquals("fallback", store.getSetting("no.such.key", "fallback"))

        store.putSpec("cpu", """{"cores":8}""")
        assertEquals("""{"cores":8}""", store.getSpec("cpu"))
    }

    @Test
    fun `the local origin exists from the first open`() {
        val labels = store.originLabels()
        assertEquals("This device", labels["local"])
        assertTrue(store.stats().chunks >= 0)
    }

    @Test
    fun `annotations and the action log are recorded in order`() {
        val id = store.addAnnotation(100, "hot room", "user")
        assertTrue(id > 0)
        assertEquals(1, store.annotations(0, 1000).size)

        store.logAction(pid = 42, start = 7, name = "pulse", action = "kill", result = "denied", elevated = false)
        val recent = store.recentActions(10)
        assertEquals(1, recent.size)
        assertEquals("kill", recent[0].action)
        assertEquals("pulse", recent[0].name)
        assertEquals(false, recent[0].elevated)
    }

    @Test
    fun `blob codec survives the round trip including NaN gaps`() {
        val values = floatArrayOf(1.5f, Float.NaN, -3.25f)
        val decoded = AndroidSqliteStore.blobToFloats(AndroidSqliteStore.floatsToBlob(values))
        assertEquals(values.size, decoded.size)
        assertEquals(1.5f, decoded[0], 0.0f)
        assertTrue(decoded[1].isNaN())
        assertEquals(-3.25f, decoded[2], 0.0f)
        assertEquals(0, AndroidSqliteStore.blobToFloats(null).size)
    }
}
