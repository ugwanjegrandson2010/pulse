package dev.pulse.android

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
 */
@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun `the shell renders its five tabs`() {
        compose.onNodeWithText("Overview").assertIsDisplayed()
        compose.onNodeWithText("Metrics").assertIsDisplayed()
        compose.onNodeWithText("Apps").assertIsDisplayed()
        compose.onNodeWithText("History").assertIsDisplayed()
        compose.onNodeWithText("Settings").assertIsDisplayed()
    }

    @Test
    fun `settings shows the verbatim permission copy`() {
        compose.onNodeWithText("Settings").performClick()
        val context: Context = ApplicationProvider.getApplicationContext()
        compose.onNodeWithText(context.getString(R.string.permission_shizuku), substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun `the package identity the permission test asserts against is the installed one`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        assertEquals("dev.pulse.android", context.packageName)
    }
}
