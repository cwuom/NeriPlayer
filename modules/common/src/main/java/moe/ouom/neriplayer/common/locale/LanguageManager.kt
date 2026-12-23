package moe.ouom.neriplayer.common.locale

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.util/LanguageManager
 * Updated: 2026/3/23
 */
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 语言管理工具类
 * Language management utility
 */
@SuppressLint("AppBundleLocaleChanges")
object LanguageManager {

    private const val PREF_NAME = "language_settings"
    private const val KEY_LANGUAGE = "selected_language"
    private const val KEY_PLATFORM_LANGUAGE_STORED = "platform_language_stored"

    /**
     * 支持的语言
     * Supported languages
     */
    enum class Language(val code: String, val nativeName: String = "") {
        SYSTEM(""),
        ENGLISH("en", "English"),
        CHINESE("zh", "简体中文"),
        CHINESE_TRADITIONAL("zh-Hant", "繁體中文"),
        JAPANESE("ja", "日本語"),
        KOREAN("ko", "한국어"),
        SPANISH("es", "Español"),
        PORTUGUESE("pt", "Português"),
        FRENCH("fr", "Français"),
        GERMAN("de", "Deutsch"),
        ITALIAN("it", "Italiano"),
        RUSSIAN("ru", "Русский"),
        TURKISH("tr", "Türkçe"),
        INDONESIAN("id", "Bahasa Indonesia"),
        VIETNAMESE("vi", "Tiếng Việt"),
        THAI("th", "ไทย");

        val locale: Locale get() = Locale.forLanguageTag(code)

        companion object {
            /** 界面里真正有翻译的语言，不含“跟随系统” */
            val translated: List<Language> = entries - SYSTEM

            /** [locale] 会用哪种语言显示，没有翻译时返回 null */
            fun matching(locale: Locale): Language? = when {
                locale.language != CHINESE.code -> translated.firstOrNull { it.locale.language == locale.language }
                locale.usesTraditionalChinese -> CHINESE_TRADITIONAL
                else -> CHINESE
            }
        }
    }

    /**
     * 获取当前设置的语言
     * Get current language setting
     */
    fun getCurrentLanguage(context: Context): Language {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val code = prefs.getString(KEY_LANGUAGE, "") ?: ""
        return Language.entries.find { it.code == code } ?: Language.SYSTEM
    }

    /**
     * 设置语言
     * Set language
     */
    // serialize readers that also publish locale state with explicit language changes
    @Synchronized
    fun setLanguage(context: Context, language: Language) {
        // 保存设置
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit {
            putString(KEY_LANGUAGE, language.code)
        }
        languageChanges.update { it + 1 }
        val locale = resolveLocale(context, language)
        NPLogger.i("LanguageManager", "Language set: $language, locale=$locale, previousDefault=${Locale.getDefault()}")
        syncPlatformApplicationLocale(context, language, locale, refresh = true)
        if (Locale.getDefault() != locale) {
            Locale.setDefault(locale)
        }
        cachedAppContext = null
        cachedAppLocale = null
    }

    private val languageChanges = MutableStateFlow(0)

    /** 语言每换一次就加一，在应用里选的和在系统设置里改的都算；界面据此重新读取 [getCurrentLanguage] */
    val changes: StateFlow<Int> = languageChanges.asStateFlow()

    private var cachedAppContext: Context? = null
    private var cachedAppLocale: Locale? = null

    // 通知、小组件等热路径每次都会取本地化 Context，记住上次确认过的平台语言，免得每次都跨进程读取
    private var confirmedPlatformLocales: LocaleList? = null

    /**
     * 应用语言设置到 Context
     * Apply language setting to Context
     *
     * 用户在系统设置里改应用语言时只能靠进程启动或配置变化感知，这些入口需传
     * [refreshPlatformLocales] 重新读取平台值：有翻译的语言直接采用，其余改回应用里选的语言
     */
    @Synchronized
    fun applyLanguage(context: Context, refreshPlatformLocales: Boolean = false): Context {
        if (refreshPlatformLocales) adoptPlatformLanguage(context)
        val language = getCurrentLanguage(context)
        val locale = resolveLocale(context, language)
        syncPlatformApplicationLocale(context, language, locale, refreshPlatformLocales)

        val isAppContext = context.applicationContext === context
        if (isAppContext && cachedAppContext != null && cachedAppLocale == locale) {
            if (Locale.getDefault() != locale) {
                Locale.setDefault(locale)
            }
            return cachedAppContext!!
        }

        if (Locale.getDefault() != locale) {
            Locale.setDefault(locale)
        }
        val newContext = localizedContext(context, language)
        if (isAppContext) {
            cachedAppContext = newContext
            cachedAppLocale = locale
        }
        return newContext
    }

    fun localizedContext(context: Context, language: Language): Context {
        val locale = resolveLocale(context, language)
        val currentLocales = context.resources.configuration.locales
        if (currentLocales.size() == 1 && currentLocales[0] == locale) {
            return context
        }
        // 只覆盖语言，让后续方向和窗口配置继续跟随系统
        val config = Configuration()
        config.setLocales(LocaleList(locale))
        return context.createConfigurationContext(config)
    }

    /** 跟随系统时用第一个有翻译的系统语言；都没有翻译就保留系统首选，界面回落到英文 */
    internal fun resolveApplicationLocale(
        language: Language,
        systemLocales: List<Locale>,
        fallbackLocale: Locale = Locale.getDefault()
    ): Locale = when (language) {
        Language.SYSTEM -> systemLocales.firstOrNull { Language.matching(it) != null }
            ?: systemLocales.firstOrNull()
            ?: fallbackLocale
        else -> language.locale
    }

    private fun resolveLocale(context: Context, language: Language): Locale = resolveApplicationLocale(
        language = language,
        systemLocales = if (language == Language.SYSTEM) readSystemLocales(context) else emptyList()
    )

    private fun readSystemLocales(context: Context): List<Locale> {
        val locales = Resources.getSystem()?.configuration?.locales
            ?: context.resources.configuration.locales
        return List(locales.size()) { index -> locales[index] }
    }

    private fun adoptPlatformLanguage(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val platformLocales = context.getSystemService(android.app.LocaleManager::class.java)?.applicationLocales ?: return
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val chosen = when {
            !platformLocales.isEmpty -> Language.matching(platformLocales[0])
            // 系统里存过的语言没了，说明用户改回了“系统默认”；从没存过的是刚升级上来，要保留应用里选的语言
            prefs.getBoolean(KEY_PLATFORM_LANGUAGE_STORED, false) -> Language.SYSTEM
            else -> null
        } ?: return
        val saved = getCurrentLanguage(context)
        if (chosen == saved) return
        NPLogger.i("LanguageManager", "Language changed in system settings: $saved -> $chosen")
        prefs.edit { putString(KEY_LANGUAGE, chosen.code) }
        languageChanges.update { it + 1 }
    }

    private fun syncPlatformApplicationLocale(
        context: Context,
        language: Language,
        locale: Locale,
        refresh: Boolean
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return
        }
        val locales = if (language == Language.SYSTEM) LocaleList.getEmptyLocaleList() else LocaleList(locale)
        if (!refresh && locales == confirmedPlatformLocales) {
            return
        }
        val localeManager = context.getSystemService(android.app.LocaleManager::class.java)
            ?: return
        val previous = localeManager.applicationLocales
        if (previous != locales) {
            NPLogger.i("LanguageManager", "System per-app language replaced: $previous -> $locales")
            localeManager.applicationLocales = locales
        }
        confirmedPlatformLocales = locales
        // 有的系统会忽略写入，读回来一致才算存进去了，否则下次会误以为用户改回了“系统默认”
        val stored = !locales.isEmpty && (previous == locales || localeManager.applicationLocales == locales)
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_PLATFORM_LANGUAGE_STORED, false) != stored) {
            prefs.edit { putBoolean(KEY_PLATFORM_LANGUAGE_STORED, stored) }
        }
    }

    /**
     * 重启 Activity
     * Restart Activity
     */
    fun restartActivity(activity: Activity) {
        activity.applyNoAnimationTransition()
        activity.recreate()
        activity.applyNoAnimationTransition()
    }

    /**
     * 初始化语言设置 (在Application中调用)
     * Initialize language setting (call in Application)
     */
    fun init(context: Context) {
        applyLanguage(context, refreshPlatformLocales = true)
    }

}

/**
 * 获取语言的显示名称
 * Get display name of language
 */
fun LanguageManager.Language.getDisplayName(context: Context): String =
    nativeName.ifEmpty { context.getString(CoreCommonR.string.language_display_system) }

private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")

internal val Locale.usesTraditionalChinese: Boolean
    get() = language == "zh" && (script == "Hant" || (script.isEmpty() && country in TRADITIONAL_CHINESE_REGIONS))

private fun Activity.applyNoAnimationTransition() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
        return
    }
    @Suppress("DEPRECATION")
    overridePendingTransition(0, 0)
}
