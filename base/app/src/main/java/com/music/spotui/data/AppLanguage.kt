package com.music.spotui.data

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

/** The app's own language (per-app locale), independent of the phone's. */
object AppLanguage {
    /** Default initial app language before any user selection. */
    const val ENGLISH = "en"

    /** Follow the phone. */
    const val SYSTEM = ""

    private const val PREFS_NAME = "settings_prefs"
    private const val KEY_USER_SET = "app_language_chosen"

    /** Languages the app has strings for, as BCP 47 tags: English first, then Automatic, then the rest alphabetically. */
    val AVAILABLE: List<String> = listOf(ENGLISH, SYSTEM) + listOf(
        "af", "am", "ar", "az", "bg", "bn", "bs", "ca", "cs", "da", "de", "el", "en-GB", "es", "es-AR", "es-MX",
        "et", "eu", "fa", "fi", "fr", "fr-CA", "gl", "gu", "hi", "hr", "hu", "id", "is", "it", "he", "ja", "kn", "ko",
        "lt", "lv", "mk", "ml", "mr", "ms", "nb", "ne", "nl", "or", "pa", "pl", "pt", "pt-BR", "pt-PT", "ro", "ru", "sk", "sl",
        "sr", "sv", "sw", "ta", "te", "th", "tl", "tr", "uk", "ur", "vi", "zh", "zh-HK", "zh-TW", "zu",
    ).sortedBy { nativeName(it).lowercase() }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun readSystemLocaleTag(context: Context): String? {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            val appCtx = context.applicationContext ?: context
            val lm = appCtx.getSystemService(android.app.LocaleManager::class.java)
            val list = lm?.applicationLocales
            if (list != null && !list.isEmpty) {
                return list[0]?.toLanguageTag()
            }
        }
        return AppCompatDelegate.getApplicationLocales().takeIf { !it.isEmpty }?.get(0)?.toLanguageTag()
    }

    private fun writeSystemLocaleTag(context: Context, tag: String) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            val appCtx = context.applicationContext ?: context
            val lm = appCtx.getSystemService(android.app.LocaleManager::class.java)
            if (lm != null) {
                lm.applicationLocales = if (tag == SYSTEM) {
                    android.os.LocaleList.getEmptyLocaleList()
                } else {
                    android.os.LocaleList.forLanguageTags(tag)
                }
            }
        }
        AppCompatDelegate.setApplicationLocales(
            if (tag == SYSTEM) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag)
        )
    }

    /** Ensures fresh installs start in English rather than inheriting a non-English phone locale. */
    fun ensureInitialEnglish(context: Context) {
        val p = prefs(context)
        if (p.getBoolean(KEY_USER_SET, false)) return
        val existing = readSystemLocaleTag(context)
        if (existing != null) {
            p.edit().putBoolean(KEY_USER_SET, true).commit()
            return
        }
        p.edit().putBoolean(KEY_USER_SET, true).commit()
        writeSystemLocaleTag(context, ENGLISH)
    }

    /** Wraps an Activity base context with the active app language so cold starts apply English on frame 0. */
    fun wrapBaseContext(base: Context): Context {
        ensureInitialEnglish(base)
        val tag = current(base)
        if (tag == SYSTEM) return base
        val target = java.util.Locale.forLanguageTag(tag)
        val locales = base.resources.configuration.locales
        val currentLocale = if (locales.isEmpty) null else locales[0]
        if (currentLocale?.toLanguageTag() == target.toLanguageTag() ||
            (tag == ENGLISH && currentLocale?.language == "en")
        ) {
            return base
        }
        val config = android.content.res.Configuration(base.resources.configuration)
        config.setLocales(android.os.LocaleList(target))
        return base.createConfigurationContext(config)
    }

    fun current(context: Context): String {
        val explicit = readSystemLocaleTag(context)
        if (explicit != null) return explicit
        return if (prefs(context).getBoolean(KEY_USER_SET, false)) SYSTEM else ENGLISH
    }

    fun apply(context: Context, tag: String) {
        prefs(context).edit().putBoolean(KEY_USER_SET, true).commit()
        writeSystemLocaleTag(context, tag)
    }

    /** The language's name in itself ("Français", "Deutsch"…). */
    fun nativeName(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        return locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
    }
}
