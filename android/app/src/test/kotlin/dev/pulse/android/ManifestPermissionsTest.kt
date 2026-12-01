package dev.pulse.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The permission claim, asserted against the real manifests.
 *
 * The project promises two things about connectivity (pulse-10 §1, §5) and this test is where
 * they stop being prose:
 *
 *   * the `local` flavour has **no** `INTERNET` permission — not denied, *undeclared*, so the
 *     OS itself refuses the socket even if the code tried;
 *   * the `sync` flavour declares exactly `INTERNET`, for the user-owned folder backup;
 *   * the base manifest declares only what monitoring genuinely needs.
 *
 * It reads the files AGP merges, so it fails on the change that would break the claim rather than
 * on a reviewer noticing. (The instrumented twin in `androidTest` re-checks the *installed* APK's
 * requested permissions, which is the claim as the platform sees it.)
 */
class ManifestPermissionsTest {

    private val main = manifest("src/main/AndroidManifest.xml")
    private val sync = manifest("src/sync/AndroidManifest.xml")

    private fun manifest(relative: String): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        val candidates = ArrayList<File>()
        while (dir != null) {
            // Both layouts: the repository root (where `android/app/src/...` hangs off it) and the
            // module directory (where `src/...` does). The runner's working directory is not
            // something this test may assume — Gradle, the IDE and the typecheck harness all
            // differ, and a test that only passes from one of them tests less than it claims.
            candidates += File(dir, relative)
            candidates += File(dir, "android/app/$relative")
            if (File(dir, "android").isDirectory && File(dir, "core").isDirectory) break
            dir = dir.parentFile
        }
        val found = candidates.firstOrNull { it.isFile }
            ?: error(
                "cannot locate $relative above ${System.getProperty("user.dir")}; " +
                    "this test must run from inside the repository so it reads the real manifests"
            )
        return found.readText()
    }

    private fun usesPermission(xml: String, name: String): Boolean =
        Regex("""<uses-permission[^>]*android:name\s*=\s*"$name"""").containsMatchIn(xml)

    @Test
    fun `base manifest declares no internet permission`() {
        assertFalse(
            "the base manifest must not declare INTERNET — the local flavour inherits from it",
            usesPermission(main, "android.permission.INTERNET")
        )
    }

    @Test
    fun `sync flavour declares internet and nothing more`() {
        assertTrue(
            "the sync flavour is the only place INTERNET may appear, and it must appear there",
            usesPermission(sync, "android.permission.INTERNET")
        )
        val declared = Regex("""<uses-permission[^>]*android:name\s*=\s*"([^"]+)"""")
            .findAll(sync)
            .map { it.groupValues[1] }
            .toList()
        assertTrue(
            "sync declares only INTERNET; found $declared",
            declared == listOf("android.permission.INTERNET")
        )
    }

    @Test
    fun `base manifest declares exactly the permissions monitoring needs`() {
        val declared = Regex("""<uses-permission[^>]*android:name\s*=\s*"([^"]+)"""")
            .findAll(main)
            .map { it.groupValues[1] }
            .toSet()
        val expected = setOf(
            // the foreground-service notification, which is how the user sees that sampling runs
            "android.permission.POST_NOTIFICATIONS",
            // TrafficStats reports fine without ACCESS_NETWORK_STATE, but the Wi-Fi link details
            // (rssi, link rate) that Overview shows need it
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.ACCESS_WIFI_STATE",
            // foreground service declaration (type is declared on the service element itself)
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE"
        )
        assertTrue(
            "unexpected permissions in the base manifest: extra=${declared - expected} " +
                "missing=${expected - declared}",
            declared == expected
        )
    }

    private val namespace = "dev.pulse.android"

    /** The android:name a manifest element carries, as written. */
    private fun declaredName(xml: String, element: String): String? =
        Regex("""<$element[^>]*?android:name\s*=\s*"([^"]+)"""").find(xml)?.groupValues?.get(1)

    /**
     * Android resolves `.Relative` against the application id, and the manifest uses that
     * spelling — so the assertion has to resolve it the same way instead of hunting for one
     * fixed string, which would be satisfied by either spelling whether or not they agree.
     */
    private fun declaredAs(xml: String, element: String, fqcn: String): Boolean {
        val raw = declaredName(xml, element) ?: return false
        return if (raw.startsWith(".")) namespace + raw == fqcn else raw == fqcn
    }

    @Test
    fun `the widget receiver and the service are declared`() {
        assertTrue(
            "MonitorService must be a declared service or startForegroundService() throws",
            declaredAs(main, "service", "dev.pulse.android.monitor.MonitorService")
        )
        assertTrue(
            "the widget receiver must be declared or the launcher will never show it",
            declaredAs(main, "receiver", "dev.pulse.android.widget.PulseWidgetReceiver")
        )
        assertTrue(
            "the activity must be declared or tapping the icon opens nothing",
            declaredAs(main, "activity", "dev.pulse.android.MainActivity")
        )
    }
}
