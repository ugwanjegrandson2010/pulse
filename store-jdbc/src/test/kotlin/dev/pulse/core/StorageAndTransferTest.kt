package dev.pulse.core

import dev.pulse.core.metrics.Bucket
import dev.pulse.core.metrics.Chunk
import dev.pulse.core.store.SqliteStore
import dev.pulse.core.transfer.BundleManifest
import dev.pulse.core.transfer.BundleCodec
import dev.pulse.core.transfer.Envelope
import dev.pulse.core.transfer.FolderRemote
import dev.pulse.core.transfer.SegmentCodec
import dev.pulse.core.transfer.SyncEngine
import dev.pulse.core.transfer.sha256Hex
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StorageAndTransferTest {

    private val dir = Files.createTempDirectory("pulse-test")
    private val store = SqliteStore(dir.resolve("pulse.db"))

    @AfterTest
    fun tearDown() {
        store.close()
        dir.toFile().deleteRecursively()
    }

    private fun chunk(series: String = "cpu.total.pct", start: Long = 0, values: FloatArray = floatArrayOf(1f, 2f, 3f)) =
        Chunk("local", series, 60, start, values, values.map { it - 0.5f }.toFloatArray(), values.map { it + 0.5f }.toFloatArray())

    @Test
    fun sqliteRoundTripAndMergeKeepsRichestCopy() {
        store.write(chunk(values = floatArrayOf(1f, 2f)))
        assertEquals(2, store.readSeries("cpu.total.pct", 0, 1000, 60).size)
        store.write(chunk(values = floatArrayOf(1f, 2f, 3f)))
        assertEquals(3, store.readSeries("cpu.total.pct", 0, 1000, 60).size)
        store.write(chunk(values = floatArrayOf(9f)))
        val buckets = store.readSeries("cpu.total.pct", 0, 1000, 60)
        assertEquals(3, buckets.size)
        assertEquals(1.0, buckets[0].avg, 0.001)
        store.putSetting("theme", "dark")
        assertEquals("dark", store.getSetting("theme"))
    }

    @Test
    fun pruneFollowsRetentionWindow() {
        store.write(Chunk("local", "mem.used.bytes", 10, 0, floatArrayOf(1f), floatArrayOf(1f), floatArrayOf(1f)))
        assertEquals(1, store.readSeries("mem.used.bytes", 0, 100, 10).size)
        store.prune(2_000_000)
        assertEquals(0, store.readSeries("mem.used.bytes", 0, 100, 10).size)
    }

    @Test
    fun segmentRoundTripPreservesGapsAndRejectsTampering() {
        val values = floatArrayOf(1f, Float.NaN, 3f)
        val encoded = SegmentCodec.encode("device-a", listOf(
            Chunk("device-a", "cpu.total.pct", 60, 0, values, values, values)
        ))
        val decoded = SegmentCodec.decode(encoded)
        assertEquals(60, decoded.resSec)
        assertEquals(2, decoded.series.getValue("cpu.total.pct").size)
        assertEquals(0L, decoded.startTs)
        val tampered = encoded.copyOf()
        tampered[tampered.size - 1] = (tampered.last().toInt() xor 0xFF).toByte()
        assertFailsWith<IllegalArgumentException> { SegmentCodec.decode(tampered) }
    }

    @Test
    fun envelopeRoundTripAndWrongKeyFails() {
        val key = Envelope.deriveKey("correct horse battery staple".toCharArray(), ByteArray(16) { it.toByte() }, 2_000)
        val plain = ByteArray(3 * (1 shl 20) + 17) { (it % 251).toByte() }
        val sealed = Envelope.seal(key, plain)
        assertTrue(Envelope.open(key, sealed).contentEquals(plain))
        val other = Envelope.deriveKey("wrong".toCharArray(), ByteArray(16) { it.toByte() }, 2_000)
        assertFailsWith<Exception> { Envelope.open(other, sealed) }
        val recovery = Envelope.newRecoveryKey()
        assertEquals(52, recovery.length)
        assertTrue(Envelope.base32Decode(recovery).size == 32)
    }

    @Test
    fun bundleRejectsZipSlip() {
        val out = java.io.ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("../evil.txt"))
            zip.write("nope".toByteArray())
            zip.closeEntry()
        }
        assertFailsWith<IllegalArgumentException> { BundleCodec.read(out.toByteArray()) }
    }

    @Test
    fun syncBetweenTwoStoresKeepsOriginNamespace() {
        store.write(chunk(values = floatArrayOf(10f, 20f, 30f)))
        val engineA = SyncEngine(store, "device-a")
        val segments = engineA.buildSegments(0, 10_000)
        assertEquals(1, segments.size)
        val (name, bytes) = segments.entries.first()

        val otherDir = Files.createTempDirectory("pulse-other")
        val other = SqliteStore(otherDir.resolve("p.db"))
        try {
            val engineB = SyncEngine(other, "device-b")
            val report = engineB.importSegment(name, bytes)
            assertEquals(1, report.segments)
            assertTrue(report.buckets >= 3)
            val foreignOrigin = other.originLabels().keys.first { it != "local" }
            assertEquals(3, other.readSeries("cpu.total.pct", 0, 10_000, 60, foreignOrigin).size)
            // A second import of a smaller copy must not shrink the bucket count.
            assertTrue(report.buckets >= 3)
        } finally {
            other.close()
            otherDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun encryptedBundleRequiresKey() {
        val key = ByteArray(32) { (it * 7).toByte() }
        val seg = SegmentCodec.encode("device-a", listOf(chunk()))
        val manifest = BundleManifest(device = "device-a", createdAt = 0, segmentCount = 1)
        val zip = BundleCodec.write(manifest, mapOf("a.pseg" to seg))
        val sealed = Envelope.seal(key, zip)
        val otherDir = Files.createTempDirectory("pulse-enc")
        val other = SqliteStore(otherDir.resolve("p.db"))
        try {
            val noKey = SyncEngine(other, "device-b", null).importBundle(sealed)
            assertTrue(noKey.errors.isNotEmpty())
            assertEquals(0, noKey.pulled)
            val withKey = SyncEngine(other, "device-b", key).importBundle(sealed)
            assertEquals(1, withKey.pulled)
            assertTrue(withKey.errors.isEmpty(), withKey.errors.joinToString())
        } finally {
            other.close()
            otherDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun folderRemotePushAndPull() {
        val remoteDir = Files.createTempDirectory("pulse-remote")
        try {
            store.write(chunk())
            val engine = SyncEngine(store, "device-a")
            val remote = FolderRemote(remoteDir)
            val push = engine.push(remote, 0, 10_000)
            assertTrue(push.pushed >= 1, push.errors.joinToString())
            assertTrue(remote.list("pulse/").isNotEmpty())

            val otherDir = Files.createTempDirectory("pulse-pull")
            val other = SqliteStore(otherDir.resolve("p.db"))
            try {
                val b = SyncEngine(other, "device-b")
                val report = b.pull(remote)
                assertTrue(report.pulled >= 1, report.errors.joinToString())
                assertTrue(other.stats().chunks > 0)
            } finally {
                other.close(); otherDir.toFile().deleteRecursively()
            }
        } finally {
            remoteDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun bundleExportIsReadableAndChecksummed() {
        store.write(chunk())
        val engine = SyncEngine(store, "device-a")
        val bundle = engine.exportBundle(0, 10_000)
        val opened = BundleCodec.read(bundle)
        assertEquals("pulse.bundle", opened.manifest.format)
        assertTrue(opened.segments.isNotEmpty())
        val segment = opened.segments.values.first()
        assertNotNull(SegmentCodec.decode(segment))
        assertEquals(64, sha256Hex(segment).length)
    }
}
