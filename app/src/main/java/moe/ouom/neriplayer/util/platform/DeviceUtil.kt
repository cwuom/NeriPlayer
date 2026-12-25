package moe.ouom.neriplayer.util.platform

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
 * File: moe.ouom.neriplayer.util/DeviceUtil
 * Updated: 2026/3/23
 */

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.content.pm.ActivityInfo
import android.graphics.Point
import android.os.Build
import android.os.LocaleList
import android.util.DisplayMetrics
import android.view.ContextThemeWrapper
import moe.ouom.neriplayer.common.device.isLandscapeDevice
import moe.ouom.neriplayer.common.locale.LanguageManager
import kotlin.math.roundToInt

// 来源 b3e03fd13 与 README「UI 缩放」：只记录了一加高密度屏叠加 0.95x 的修正，未记录原因和验证机型，调整前需真机复核
internal const val ONEPLUS_HIGH_DENSITY_DPI_THRESHOLD = 500
internal const val ONEPLUS_HIGH_DENSITY_UI_SCALE = 0.95f
internal const val PHONE_SMALLEST_SCREEN_WIDTH_DP = 600

internal fun isCarUiMode(uiMode: Int): Boolean =
    uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_CAR

internal fun supportsTabletNavigationBarHiding(
    smallestScreenWidthDp: Int,
    uiMode: Int,
    isAutomotive: Boolean
): Boolean = smallestScreenWidthDp >= PHONE_SMALLEST_SCREEN_WIDTH_DP && !isCarUiMode(uiMode) && !isAutomotive

// 车机、电视和横着装的屏幕，短边经常小于手机和平板的分界值，锁定竖屏会让横屏窗口只剩中间一条
internal fun usesPhonePortraitLock(smallestScreenWidthDp: Int, uiMode: Int, landscapeDevice: Boolean = false): Boolean =
    smallestScreenWidthDp < PHONE_SMALLEST_SCREEN_WIDTH_DP &&
        !isCarUiMode(uiMode) && !isTelevisionUiMode(uiMode) && !landscapeDevice

internal fun Activity.usesPhonePortraitLock(): Boolean =
    usesPhonePortraitLock(orientationPolicySmallestWidthDp(), resources.configuration.uiMode, isLandscapeDevice())

internal fun isOnePlusHighDensityDisplay(
    manufacturer: String?,
    brand: String?,
    densityDpi: Int
): Boolean {
    if (densityDpi < ONEPLUS_HIGH_DENSITY_DPI_THRESHOLD) {
        return false
    }
    return listOf(manufacturer, brand).any { value ->
        value?.trim()?.equals("oneplus", ignoreCase = true) == true
    }
}

internal fun resolveOnePlusHighDensityUiScale(
    userScale: Float,
    manufacturer: String?,
    brand: String?,
    densityDpi: Int
): Float {
    return if (isOnePlusHighDensityDisplay(manufacturer, brand, densityDpi)) {
        userScale * ONEPLUS_HIGH_DENSITY_UI_SCALE
    } else {
        userScale
    }
}

internal fun resolveOnePlusHighDensityDensityDpi(
    manufacturer: String?,
    brand: String?,
    densityDpi: Int
): Int {
    return if (isOnePlusHighDensityDisplay(manufacturer, brand, densityDpi)) {
        (densityDpi * ONEPLUS_HIGH_DENSITY_UI_SCALE).roundToInt()
    } else {
        densityDpi
    }
}

internal fun applyOnePlusHighDensityDisplayCorrection(context: Context): Context {
    if (context.hasOnePlusHighDensityCorrection()) {
        return context
    }
    val densityDpi = context.resources.displayMetrics.densityDpi
    val correctedDensityDpi = resolveOnePlusHighDensityDensityDpi(
        manufacturer = Build.MANUFACTURER,
        brand = Build.BRAND,
        densityDpi = densityDpi
    )
    if (correctedDensityDpi == densityDpi) {
        return context
    }
    // 新配置不会继承父 Context 的语言覆盖，只保留显式语言和密度
    val configuration = Configuration()
    configuration.densityDpi = correctedDensityDpi
    val language = LanguageManager.getCurrentLanguage(context)
    if (language != LanguageManager.Language.SYSTEM) {
        configuration.setLocales(LocaleList.forLanguageTags(language.code))
    }
    return OnePlusHighDensityContextWrapper(context, configuration)
}

// use the configuration context as the base so independent windows receive the same metrics
private class OnePlusHighDensityContextWrapper(
    base: Context,
    configuration: Configuration
) : ContextThemeWrapper(base.createConfigurationContext(configuration), 0)

private fun Context.hasOnePlusHighDensityCorrection(): Boolean {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is OnePlusHighDensityContextWrapper) {
            return true
        }
        current = current.baseContext
    }
    return false
}

internal fun smallestWidthDpOf(widthPx: Int, heightPx: Int, densityDpi: Int): Int {
    if (widthPx <= 0 || heightPx <= 0 || densityDpi <= 0) return 0
    return minOf(widthPx, heightPx) * DisplayMetrics.DENSITY_DEFAULT / densityDpi
}

/**
 * 决定是否按手机锁定方向时使用的最短边：取当前窗口与屏幕可给出的最大窗口中较大的一个
 *
 * 折叠屏在外屏锁竖屏后展开，系统可能先把应用留在内屏的竖屏兼容窗口里，此时当前窗口仍是手机宽度；
 * 只看当前窗口会继续锁竖屏，应用就一直拿不到内屏的完整窗口
 */
internal fun resolveOrientationPolicySmallestWidthDp(
    windowSmallestWidthDp: Int,
    maximumWindowWidthPx: Int,
    maximumWindowHeightPx: Int,
    densityDpi: Int
): Int = maxOf(
    windowSmallestWidthDp,
    smallestWidthDpOf(maximumWindowWidthPx, maximumWindowHeightPx, densityDpi)
)

internal fun Activity.orientationPolicySmallestWidthDp(): Int {
    val windowSmallestWidthDp = resources.configuration.smallestScreenWidthDp
    // 读不到屏幕尺寸时退回只看当前窗口，与原有行为一致
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.maximumWindowMetrics
            val densityDpi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                (metrics.density * DisplayMetrics.DENSITY_DEFAULT).roundToInt()
            } else {
                Resources.getSystem().displayMetrics.densityDpi
            }
            resolveOrientationPolicySmallestWidthDp(
                windowSmallestWidthDp,
                metrics.bounds.width(),
                metrics.bounds.height(),
                densityDpi
            )
        } else {
            val size = Point()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealSize(size)
            resolveOrientationPolicySmallestWidthDp(
                windowSmallestWidthDp,
                size.x,
                size.y,
                Resources.getSystem().displayMetrics.densityDpi
            )
        }
    }.getOrDefault(windowSmallestWidthDp)
}

/**
 * 仅对手机锁定竖屏，平板、折叠屏内屏、车机、电视等设备保持系统默认方向
 */
fun Activity.lockPortraitIfPhone() {
    requestedOrientation = if (usesPhonePortraitLock()) {
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    } else {
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
}
