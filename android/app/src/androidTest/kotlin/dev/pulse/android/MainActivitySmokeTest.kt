package dev.pulse.android

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app boots on a device: the shell, its tabs and the §9 copy are rendered by the real
 * composables against a real lifecycle, not just type-checked.
 *
 * This is deliberately a *smoke* test. It proves the Activity starts, the navigation shell is
 * there, and the permission copy a user reads survives a real resource lookup — the things that
 * fail on the first frame and that no amount of Kotlin type-checking can see.
 *
 * Method names are camelCase on purpose: DEX below version 040 — which `minSdk 26` compiles
 * to — rejects space characters in a SimpleName, so a backticked name with spaces fails at
 * `dexBuilder`, not at test time. `packaging/android/typecheck.sh` gate 5 enforces this.
 */
@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun shellRendersItsFiveTabs() {
        compose.onNodeWithText("Overview").assertIsDisplayed()
        compose.onNodeWithText("Metrics").assertIsDisplayed()
        compose.onNodeWithText("Apps").assertIsDisplayed()
        compose.onNodeWithText("History").assertIsDisplayed()
        compose.onNodeWithText("Settings").assertIsDisplayed()
    }

    @Test
    fun settingsShowsTheVerbatimPermissionCopy() {
        compose.onNodeWithText("Settings").performClick()
        val context: Context = ApplicationProvider.getApplicationContext()
        // The settings screen is a scrolling column and the Shizuku row is the last permission,
        // so on a phone it starts below the fold. Scroll to it rather than assuming a viewport
        // height: the claim under test is that the copy is rendered, not where it lands.
        compose.onNodeWithText(context.getString(R.string.permission_shizuku), substring = true)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun packageIdentityIsTheInstalledOne() {
        val context: Context = ApplicationProvider.getApplicationContext()
        assertEquals("dev.pulse.android", context.packageName)
    }
}
