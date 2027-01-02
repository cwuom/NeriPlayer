package moe.ouom.neriplayer.data.settings.appearance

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
 * File: moe.ouom.neriplayer.data.settings/ThemePreferenceSnapshot
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.settings.SettingsKeys
import moe.ouom.neriplayer.data.settings.dataStore
import android.content.Context
import android.os.Looper
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

private const val THEME_SNAPSHOT_PREFS = "theme_snapshot_cache"
private const val THEME_DYNAMIC_COLOR_KEY = "dynamic_color"
private const val THEME_FORCE_DARK_KEY = "force_dark"
private const val THEME_FOLLOW_SYSTEM_DARK_KEY = "follow_system_dark"
private const val THEME_UI_STYLE_KEY = "ui_style"
private const val THEME_CUSTOM_FONT_PATH_KEY = "custom_font_path"
private const val THEME_CUSTOM_FONT_NAME_KEY = "custom_font_name"
private val themeSnapshotWarmupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

fun readThemePreferenceSnapshotSync(context: Context): ThemePreferenceSnapshot {
    readCachedThemePreferenceSnapshot(context)?.let { return it }

    if (Looper.myLooper() == Looper.getMainLooper()) {
        warmThemePreferenceSnapshot(context)
        return ThemePreferenceSnapshot()
    }

    return runCatching {
        runBlocking {
            val prefs = context.dataStore.data.first()
            ThemePreferenceSnapshot(
                dynamicColor = prefs[SettingsKeys.DYNAMIC_COLOR] ?: true,
                forceDark = prefs[SettingsKeys.FORCE_DARK] ?: false,
                followSystemDark = prefs[SettingsKeys.FOLLOW_SYSTEM_DARK] ?: true,
                uiStyle = UiStyle.fromStorage(prefs[SettingsKeys.UI_STYLE]),
                customFontPath = prefs[SettingsKeys.CUSTOM_FONT_PATH]?.takeIf { it.isNotBlank() },
                customFontName = prefs[SettingsKeys.CUSTOM_FONT_NAME]?.takeIf { it.isNotBlank() }
            )
        }
    }.logFailure("ThemeSnapshot") { "Failed to load theme settings, caching the default theme" }.getOrElse {
        ThemePreferenceSnapshot()
    }.also { snapshot ->
        persistThemePreferenceSnapshot(context, snapshot)
    }
}

private fun warmThemePreferenceSnapshot(context: Context) {
    val appContext = context.applicationContext
    themeSnapshotWarmupScope.launch {
        runCatching {
            val prefs = appContext.dataStore.data.first()
            ThemePreferenceSnapshot(
                dynamicColor = prefs[SettingsKeys.DYNAMIC_COLOR] ?: true,
                forceDark = prefs[SettingsKeys.FORCE_DARK] ?: false,
                followSystemDark = prefs[SettingsKeys.FOLLOW_SYSTEM_DARK] ?: true,
                uiStyle = UiStyle.fromStorage(prefs[SettingsKeys.UI_STYLE]),
                customFontPath = prefs[SettingsKeys.CUSTOM_FONT_PATH]?.takeIf { it.isNotBlank() },
                customFontName = prefs[SettingsKeys.CUSTOM_FONT_NAME]?.takeIf { it.isNotBlank() }
            )
        }.logFailure("ThemeSnapshot") { "Failed to warm theme settings, keeping the default theme" }.onSuccess { snapshot ->
            persistThemePreferenceSnapshot(appContext, snapshot)
        }
    }
}

fun persistThemePreferenceSnapshot(
    context: Context,
    snapshot: ThemePreferenceSnapshot
) {
    context.getSharedPreferences(THEME_SNAPSHOT_PREFS, Context.MODE_PRIVATE).edit {
        putBoolean(THEME_DYNAMIC_COLOR_KEY, snapshot.dynamicColor)
        putBoolean(THEME_FORCE_DARK_KEY, snapshot.forceDark)
        putBoolean(THEME_FOLLOW_SYSTEM_DARK_KEY, snapshot.followSystemDark)
        putString(THEME_UI_STYLE_KEY, snapshot.uiStyle.storageValue)
        if (snapshot.customFontPath.isNullOrBlank()) {
            remove(THEME_CUSTOM_FONT_PATH_KEY)
            remove(THEME_CUSTOM_FONT_NAME_KEY)
        } else {
            putString(THEME_CUSTOM_FONT_PATH_KEY, snapshot.customFontPath)
            if (snapshot.customFontName.isNullOrBlank()) {
                remove(THEME_CUSTOM_FONT_NAME_KEY)
            } else {
                putString(THEME_CUSTOM_FONT_NAME_KEY, snapshot.customFontName)
            }
        }
    }
}

internal fun persistThemeCustomFont(context: Context, path: String?, displayName: String? = null) {
    context.getSharedPreferences(THEME_SNAPSHOT_PREFS, Context.MODE_PRIVATE).edit {
        if (path.isNullOrBlank()) {
            remove(THEME_CUSTOM_FONT_PATH_KEY)
            remove(THEME_CUSTOM_FONT_NAME_KEY)
        } else {
            putString(THEME_CUSTOM_FONT_PATH_KEY, path)
            if (displayName.isNullOrBlank()) {
                remove(THEME_CUSTOM_FONT_NAME_KEY)
            } else {
                putString(THEME_CUSTOM_FONT_NAME_KEY, displayName)
            }
        }
    }
}

internal fun persistThemeUiStyle(context: Context, value: UiStyle) {
    context.getSharedPreferences(THEME_SNAPSHOT_PREFS, Context.MODE_PRIVATE).edit {
        putString(THEME_UI_STYLE_KEY, value.storageValue)
    }
}

internal fun persistThemeDynamicColor(context: Context, value: Boolean) {
    context.getSharedPreferences(THEME_SNAPSHOT_PREFS, Context.MODE_PRIVATE).edit {
        putBoolean(THEME_DYNAMIC_COLOR_KEY, value)
    }
}

internal fun persistThemeForceDark(context: Context, value: Boolean) {
    context.getSharedPreferences(THEME_SNAPSHOT_PREFS, Context.MODE_PRIVATE).edit {
        putBoolean(THEME_FORCE_DARK_KEY, value)
    }
}

internal fun persistThemeFollowSystemDark(context: Context, value: Boolean) {
    context.getSharedPreferences(THEME_SNAPSHOT_PREFS, Context.MODE_PRIVATE).edit {
        putBoolean(THEME_FOLLOW_SYSTEM_DARK_KEY, value)
    }
}

internal fun persistThemeModeSnapshot(
    context: Context,
    followSystemDark: Boolean,
    forceDark: Boolean
) {
    val prefs = context.getSharedPreferences(THEME_SNAPSHOT_PREFS, Context.MODE_PRIVATE)
    prefs.edit {
        putBoolean(THEME_DYNAMIC_COLOR_KEY, prefs.getBoolean(THEME_DYNAMIC_COLOR_KEY, true))
        putBoolean(THEME_FORCE_DARK_KEY, forceDark)
        putBoolean(THEME_FOLLOW_SYSTEM_DARK_KEY, followSystemDark)
    }
}

private fun readCachedThemePreferenceSnapshot(context: Context): ThemePreferenceSnapshot? {
    val prefs = context.getSharedPreferences(THEME_SNAPSHOT_PREFS, Context.MODE_PRIVATE)
    if (
        !prefs.contains(THEME_DYNAMIC_COLOR_KEY) ||
        !prefs.contains(THEME_FORCE_DARK_KEY) ||
        !prefs.contains(THEME_FOLLOW_SYSTEM_DARK_KEY)
    ) {
        return null
    }
    return ThemePreferenceSnapshot(
        dynamicColor = prefs.getBoolean(THEME_DYNAMIC_COLOR_KEY, true),
        forceDark = prefs.getBoolean(THEME_FORCE_DARK_KEY, false),
        followSystemDark = prefs.getBoolean(THEME_FOLLOW_SYSTEM_DARK_KEY, true),
        uiStyle = UiStyle.fromStorage(prefs.getString(THEME_UI_STYLE_KEY, null)),
        customFontPath = prefs.getString(THEME_CUSTOM_FONT_PATH_KEY, null)?.takeIf { it.isNotBlank() },
        customFontName = prefs.getString(THEME_CUSTOM_FONT_NAME_KEY, null)?.takeIf { it.isNotBlank() }
    )
}
