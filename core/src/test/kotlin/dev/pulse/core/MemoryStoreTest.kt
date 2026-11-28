package dev.pulse.core

import dev.pulse.core.metrics.Chunk
import dev.pulse.core.store.MemoryStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The in-memory [dev.pulse.core.store.Store]. It backs the Android build and lets the Store
 * contract be exercised without a database file, so its semantics are pinned here: the same
 * upsert rule, the same gap handling and the same retention horizon as the SQLite store.
 */
class MemoryStoreTest {

    private fun chunk(start: Long, values: FloatArray, res: Int = 10) =
        Chunk("local", "cpu.total.pct", res, start, values, values, values)

    @Test
    fun writeThenReadReturnsTheBuckets() {
        val store = MemoryStore()
        store.write(chunk(1000L, floatArrayOf(10f, 20f, 30f)))
        val buckets = store.readSeries("cpu.total.pct", 990L, 1040L, 10, "local")
        assertEquals(3, buckets.size)
        assertEquals(1000L, buckets[0].startSec)
        assertEquals(20.0, buckets[1].avg, 1e-9)
        assertEquals(1020L, buckets[2].startSec)
    }

    @Test
    fun shorterColumnNeverReplacesALongerOne() {
        val store = MemoryStore()
        store.write(chunk(1000L, floatArrayOf(1f, 2f, 3f)))
        store.write(chunk(1000L, floatArrayOf(9f)))
        assertEquals(3, store.readSeries("cpu.total.pct", 0L, 2000L, 10, "local").size)
    }

    @Test
    fun gapsStayGaps() {
        val store = MemoryStore()
        store.write(chunk(1000L, floatArrayOf(1f, Float.NaN, 3f)))
        val points = store.readPoints("cpu.total.pct", 0L, 2000L, 10, "local")
        assertEquals(2, points.size)
        assertTrue(points.none { it.avg.isNaN() })
    }

    @Test
    fun windowExcludesChunksOutsideIt() {
        val store = MemoryStore()
        store.write(chunk(1000L, floatArrayOf(1f, 2f)))
        store.write(chunk(5000L, floatArrayOf(3f, 4f)))
        assertEquals(2, store.readSeries("cpu.total.pct", 1000L, 1020L, 10, "local").size)
        assertEquals(2, store.readSeries("cpu.total.pct", 5000L, 5020L, 10, "local").size)
    }

    @Test
    fun resolutionsAndBestResolution() {
        val store = MemoryStore()
        store.write(chunk(1000L, floatArrayOf(1f), res = 10))
        store.write(chunk(1000L, floatArrayOf(1f), res = 60))
        assertEquals(listOf(10, 60), store.availableResolutions("cpu.total.pct"))
        assertEquals(10, store.bestResolution(3600))
        assertEquals(900, store.bestResolution(1_000_000))
    }

    @Test
    fun exportReturnsWholeChunks() {
        val store = MemoryStore()
        store.write(chunk(1000L, floatArrayOf(1f, 2f, 3f)))
        val exported = store.exportChunks(0L, 2000L, 10)
        assertEquals(1, exported.size)
        assertEquals(3, exported[0].count)
    }

    @Test
    fun pruneDropsExpiredChunksOnly() {
        val store = MemoryStore()
        val now = 1_000_000L
        store.write(chunk(now - 10 * 3600L, floatArrayOf(1f), res = 10)) // inside the 24 h tier
        store.write(chunk(now - 48 * 3600L, floatArrayOf(1f), res = 10)) // past the 24 h tier
        store.write(chunk(now - 8 * 86_400L, floatArrayOf(1f), res = 60)) // past the 7 d tier
        store.write(chunk(now - 86_400L, floatArrayOf(1f), res = 60)) // inside the 7 d tier
        store.prune(now)
        assertEquals(2L, store.stats().chunks)
    }

    @Test
    fun settingsSpecAnnotationsAndActionsRoundTrip() {
        val store = MemoryStore()
        store.putSetting("theme", "dark")
        assertEquals("dark", store.getSetting("theme"))
        assertEquals("fallback", store.getSetting("missing", "fallback"))
        store.putSpec("cpu", """{"cores":8}""")
        assertEquals("""{"cores":8}""", store.getSpec("cpu"))

        val id = store.addAnnotation(1500L, "kernel update")
        assertTrue(id > 0L)
        assertEquals(1, store.annotations(1000L, 2000L).size)
        assertEquals(0, store.annotations(2000L, 3000L).size)

        store.logAction(42L, 100L, "chrome", "end", "ok", false)
        assertEquals(1, store.recentActions(10).size)
        assertEquals("chrome", store.recentActions(10)[0].name)
    }

    @Test
    fun originLabelsNameTheLocalOrigin() {
        val store = MemoryStore()
        store.write(chunk(1000L, floatArrayOf(1f)))
        assertEquals("This device", store.originLabels()["local"])
    }
}
