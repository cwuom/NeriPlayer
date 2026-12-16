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

/**
 * 语言管理工具类
 * Language management utility
 */
@SuppressLint("AppBundleLocaleChanges")
object LanguageManager {

    private const val PREF_NAME = "language_settings"
    private const val KEY_LANGUAGE = "selected_language"

    /**
     * 支持的语言
     * Supported languages
     */
    enum class Language(val code: String) {
        CHINESE("zh"),
        ENGLISH("en"),
        SYSTEM("")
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
        val locale = resolveLocale(context, language)
        NPLogger.i("LanguageManager", "Language set: $language, locale=$locale, previousDefault=${Locale.getDefault()}")
        syncPlatformApplicationLocale(context, language, locale, refresh = true)
        if (Locale.getDefault() != locale) {
            Locale.setDefault(locale)
        }
        cachedAppContext = null
        cachedAppLocale = null
    }

    private var cachedAppContext: Context? = null
    private var cachedAppLocale: Locale? = null

    // 通知、小组件等热路径每次都会取本地化 Context，记住上次确认过的平台语言，免得每次都跨进程读取
    private var confirmedPlatformLocales: LocaleList? = null

    /**
     * 应用语言设置到 Context
     * Apply language setting to Context
     *
     * 用户在系统设置里改应用语言时只能靠进程启动或配置变化感知，这些入口需传
     * [refreshPlatformLocales] 重新读取平台值并纠正
     */
    @Synchronized
    fun applyLanguage(context: Context, refreshPlatformLocales: Boolean = false): Context {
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

    internal fun resolveApplicationLocale(
        language: Language,
        systemLocales: List<Locale>,
        fallbackLocale: Locale = Locale.getDefault()
    ): Locale = when (language) {
        Language.CHINESE -> Locale.forLanguageTag("zh")
        Language.ENGLISH -> Locale.forLanguageTag("en")
        Language.SYSTEM -> systemLocales.firstOrNull() ?: fallbackLocale
    }

    private fun resolveLocale(context: Context, language: Language): Locale = when (language) {
        Language.CHINESE -> Locale.forLanguageTag("zh")
        Language.ENGLISH -> Locale.forLanguageTag("en")
        Language.SYSTEM -> resolveApplicationLocale(
            language = language,
            systemLocales = readSystemLocales(context)
        )
    }

    private fun readSystemLocales(context: Context): List<Locale> {
        val locales = Resources.getSystem()?.configuration?.locales
            ?: context.resources.configuration.locales
        return List(locales.size()) { index -> locales[index] }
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
        val locales = when (language) {
            Language.SYSTEM -> LocaleList.getEmptyLocaleList()
            Language.CHINESE, Language.ENGLISH -> LocaleList(locale)
        }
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
fun LanguageManager.Language.getDisplayName(context: Context): String = when (this) {
    LanguageManager.Language.CHINESE -> context.getString(CoreCommonR.string.language_display_chinese)
    LanguageManager.Language.ENGLISH -> context.getString(CoreCommonR.string.language_display_english)
    LanguageManager.Language.SYSTEM -> context.getString(CoreCommonR.string.language_display_system)
}

private fun Activity.applyNoAnimationTransition() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
        return
    }
    @Suppress("DEPRECATION")
    overridePendingTransition(0, 0)
}
