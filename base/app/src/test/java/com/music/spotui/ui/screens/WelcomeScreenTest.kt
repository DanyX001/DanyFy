package com.music.spotui.ui.screens

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.os.LocaleListCompat
import com.danyfy.engine.R
import com.music.spotui.data.AppLanguage
import com.music.spotui.di.Graph
import org.junit.After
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
class WelcomeScreenTest {
    @get:Rule val rule = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()

    private fun resetPrefs() {
        app.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSystemService(android.app.LocaleManager::class.java).applicationLocales = android.os.LocaleList.getEmptyLocaleList()
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }

    @Before fun setUp() {
        Graph::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, app)
        resetPrefs()
        AppLanguage.ensureInitialEnglish(app)
    }

    @After fun tearDown() {
        resetPrefs()
    }

    @Test fun `welcome screen displays English language selector and opens picker sheet`() {
        rule.setContent {
            MaterialTheme {
                WelcomeScreen(onLogin = {})
            }
        }

        val button = rule.onNodeWithTag("welcome_language_button")
        button.assertIsDisplayed()
        rule.onNodeWithText(AppLanguage.nativeName(AppLanguage.ENGLISH)).assertIsDisplayed()

        button.performClick()
        rule.waitForIdle()

        val title = app.getString(R.string.settings_item_app_language_title)
        val autoLabel = app.getString(R.string.language_auto)
        rule.onNodeWithText(title).assertIsDisplayed()
        rule.onNodeWithText(autoLabel).assertIsDisplayed()

        rule.onNodeWithTag("lang_option_auto")
            .assertHasClickAction()
            .performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        assertEquals(AppLanguage.SYSTEM, AppLanguage.current(app))
        rule.onNodeWithText(autoLabel).assertIsDisplayed()
    }
}
