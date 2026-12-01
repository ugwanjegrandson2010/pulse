package dev.pulse.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * pulse-10 §9 permission copy, verbatim.
 *
 * The spec requires these three sentences word for word, and `res/values/strings.xml` says the
 * same. A doc test that quotes the file would drift the moment somebody "improves" the wording in
 * one place, so the wording is pinned here instead: the resource is the copy the user reads, and
 * this is the claim that it matches the spec.
 *
 * (The instrumented run also proves the strings resolve on a real device — no missing-resource
 * crash on a locale we ship.)
 *
 * Method names are camelCase on purpose: DEX below version 040 — which `minSdk 26` compiles
 * to — rejects space characters in a SimpleName, so a backticked name with spaces fails at
 * `dexBuilder`, not at test time. `packaging/android/typecheck.sh` gate 5 enforces this.
 */
@RunWith(AndroidJUnit4::class)
class PermissionCopyTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun notificationPermissionCopyIsVerbatim() {
        assertEquals(
            "Pulse needs a notification to keep sampling while you're in another app. " +
                "You can turn it off later, but monitoring will stop.",
            context.getString(R.string.permission_notifications)
        )
    }

    @Test
    fun usageAccessPermissionCopyIsVerbatim() {
        assertEquals(
            "Optional. Lets Pulse show which apps used the network. " +
                "Android requires a separate settings screen for this.",
            context.getString(R.string.permission_usage_access)
        )
    }

    @Test
    fun shizukuPermissionCopyIsVerbatim() {
        assertEquals(
            "Optional. Android hides other apps' processes from normal apps. " +
                "Shizuku grants Pulse the same view ADB has — no root, revocable at any time.",
            context.getString(R.string.permission_shizuku)
        )
    }

    @Test
    fun widgetLabelsDistinguishLiveFromStale() {
        assertEquals("Live", context.getString(R.string.widget_live))
        // The stale label must carry its timestamp: an unlabelled old number reads as live.
        assertEquals("As of 12:30", context.getString(R.string.widget_stale, "12:30"))
    }
}
