package dev.pulse.android

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The permission promise, checked against the *installed* package rather than the source files.
 *
 * This is the same claim as the JVM test in `src/test`, from the other side: that one reads the
 * manifests this build would merge, this one asks the platform what the APK on the device
 * actually requested. Between them, "the `local` build cannot reach the network" is a statement
 * about the artifact, not about the repository.
 *
 * CI runs the instrumented task once per flavour, so `BuildConfig.FLAVOR` is the authority on
 * which half of the claim is under test.
 *
 * Method names are camelCase on purpose: DEX below version 040 — which `minSdk 26` compiles
 * to — rejects space characters in a SimpleName, so a backticked name with spaces fails at
 * `dexBuilder`, not at test time. `packaging/android/typecheck.sh` gate 5 enforces this.
 */
@RunWith(AndroidJUnit4::class)
class InstalledPermissionsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun requestedPermissions(): Set<String> {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        return info.requestedPermissions?.toSet() ?: emptySet()
    }

    private val monitoringPermissions = setOf(
        "android.permission.FOREGROUND_SERVICE",
        "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.ACCESS_WIFI_STATE"
    )

    // Three permissions no source file in this repository declares, read off the *built* APKs
    // with `aapt2 dump badging` in CI before this set was written here:
    //   - RECEIVE_BOOT_COMPLETED and WAKE_LOCK arrive with androidx.work, which glance-appwidget
    //     pulls in transitively (work-runtime 2.7.1, in both flavours — the `sync` flavour only
    //     adds the newer work-runtime-ktx for the backup worker). Neither reaches the network.
    //   - ${applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION is androidx.core's
    //     app-private, signature-level permission for its dynamic receivers.
    // A library upgrading and injecting a fourth one fails this test loudly, which is the point:
    // the exact set is the claim, so a drift in it must be re-decided by a human.
    private val libraryInjectedPermissions = setOf(
        "android.permission.RECEIVE_BOOT_COMPLETED",
        "android.permission.WAKE_LOCK",
        "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    )

    @Test
    fun requestedSetIsExactlyWhatTheFlavourAllows() {
        val expected = monitoringPermissions + libraryInjectedPermissions +
            if (BuildConfig.FLAVOR == "sync") setOf("android.permission.INTERNET") else emptySet()
        assertEquals(
            "flavour ${BuildConfig.FLAVOR} requested a different permission set than the built " +
                "APK declares — a stray permission here is a claim the build can no longer back",
            expected,
            requestedPermissions()
        )
    }

    @Test
    fun localBuildRequestsNoInternetPermission() {
        // On the sync flavour this assertion is about the other build; the exact-set test above
        // already pins sync to "INTERNET and nothing more".
        assumeFalse(BuildConfig.FLAVOR == "sync")
        val requested = requestedPermissions()
        assertTrue(
            "the local flavour must not even *declare* INTERNET — no denial dialog, no code " +
                "path, the platform refuses the socket outright",
            !requested.contains("android.permission.INTERNET")
        )
        assertFalse(
            "no other network-adjacent permission may hide in the local build",
            requested.any { it.contains("RECORD_AUDIO") || it.contains("READ_PHONE_STATE") }
        )
    }
}
