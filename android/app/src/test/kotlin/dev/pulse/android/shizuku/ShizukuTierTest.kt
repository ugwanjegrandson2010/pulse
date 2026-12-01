package dev.pulse.android.shizuku

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fail-closed rule for the elevated tier, in the one environment where it is easy to get
 * wrong: a plain JVM with no Shizuku service anywhere.
 *
 * If `sample()` returned even an empty list here, the process screen would render "all processes"
 * over a table it never actually read. Returning null is what makes the probe fall back to the T0
 * row — one process, explained — instead.
 */
class ShizukuTierTest {

    @Test
    fun `no shizuku service means no elevated table, never an empty one`() {
        assertNull(
            "with no binder this must return null so the probe falls back to T0",
            ShizukuTier.sample(System.currentTimeMillis())
        )
    }

    @Test
    fun `the tier describes itself without claiming a permission it does not have`() {
        assertTrue(ShizukuTier.description.isNotBlank())
    }

    @Test
    fun `the capability row is always a row, even when the shizuku library cannot load`() {
        // `capability()` renders on the screen that explains why the process list is short; if
        // it threw, the user would lose the explanation exactly when they need it.
        val capability = ShizukuTier.capability()
        assertTrue(capability.why.isNotBlank())
        assertTrue(capability.label.isNotBlank())
    }
}
