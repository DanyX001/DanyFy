package com.music.spotui.ui.components

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.danyfy.engine.R
import com.music.spotui.di.Graph
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
class LoginHelpTest {
    @get:Rule val rule = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        Graph::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, app)
    }

    @Test fun `login overlay renders only compact top-right copy icon without google popup or text pills`() {
        val oauthUrl = "https://accounts.google.com/o/oauth2/v2/auth?client_id=123"
        rule.setContent {
            MaterialTheme {
                LoginHelpButton(
                    activeUrl = oauthUrl,
                    onCopyLink = { url -> copyLoginLink(app, url) },
                )
            }
        }

        val copyLabel = app.getString(R.string.login_copy_link)
        val copiedLabel = app.getString(R.string.login_copied)

        rule.onNodeWithTag("login_copy_link_button").assertIsDisplayed()
        rule.onNodeWithContentDescription(copyLabel).assertIsDisplayed()

        // Neither the removed Google warning popup nor the old text pills should appear anywhere.
        rule.onAllNodesWithText(copyLabel).assertCountEquals(0)
        rule.onAllNodesWithText(app.getString(R.string.login_browser_pill)).assertCountEquals(0)
        rule.onAllNodesWithText(app.getString(R.string.login_help_button)).assertCountEquals(0)
        rule.onAllNodesWithText(app.getString(R.string.login_google_title)).assertCountEquals(0)
        rule.onAllNodesWithText(app.getString(R.string.login_open_browser)).assertCountEquals(0)
        rule.onAllNodesWithText(app.getString(R.string.login_use_email_code)).assertCountEquals(0)

        rule.onNodeWithTag("login_copy_link_button").performClick()
        rule.waitForIdle()

        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(oauthUrl, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        rule.onNodeWithContentDescription(copiedLabel).assertIsDisplayed()
    }
}
