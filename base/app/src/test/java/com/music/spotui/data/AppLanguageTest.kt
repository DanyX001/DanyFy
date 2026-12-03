package com.music.spotui.data

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru", application = Application::class)
class AppLanguageTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun resetState() {
        app.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.getEmptyLocaleList()
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }

    @Before fun setUp() = resetState()
    @After fun tearDown() = resetState()

    @Test fun `fresh launch starts in English regardless of phone locale`() {
        assertEquals(AppLanguage.ENGLISH, AppLanguage.AVAILABLE.first())
        assertEquals(1, AppLanguage.AVAILABLE.count { it == AppLanguage.ENGLISH })
        assertEquals(AppLanguage.ENGLISH, AppLanguage.current(app))

        val wrapped = AppLanguage.wrapBaseContext(app)

        assertEquals(AppLanguage.ENGLISH, AppLanguage.current(app))
        assertEquals("en", app.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
        assertEquals("en", wrapped.resources.configuration.locales[0].language)
    }

    @Test fun `explicitly choosing Automatic is preserved on subsequent launches`() {
        AppLanguage.ensureInitialEnglish(app)
        AppLanguage.apply(app, AppLanguage.SYSTEM)

        assertEquals(AppLanguage.SYSTEM, AppLanguage.current(app))

        val wrapped = AppLanguage.wrapBaseContext(app)
        assertEquals(AppLanguage.SYSTEM, AppLanguage.current(app))
        assertEquals("ru", wrapped.resources.configuration.locales[0].language)
    }

    @Test fun `explicit non-English choice overrides startup English default`() {
        AppLanguage.ensureInitialEnglish(app)
        AppLanguage.apply(app, "ru")

        assertEquals("ru", AppLanguage.current(app))

        AppLanguage.ensureInitialEnglish(app)
        assertEquals("ru", AppLanguage.current(app))
        assertEquals("ru", app.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
    }
}
