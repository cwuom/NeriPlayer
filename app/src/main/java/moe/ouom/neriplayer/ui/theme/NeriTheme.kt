package moe.ouom.neriplayer.ui.theme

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
 * File: moe.ouom.neriplayer.ui.theme/NeriTheme
 * Created: 2025/8/8
 */

import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import android.os.Build
import androidx.compose.animation.core.AnimationConstants
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.graphics.toColorInt
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import moe.ouom.neriplayer.data.settings.appearance.ThemeDefaults

// Material 标题层级用 Medium 字重, 大标题栏与歌名更有分量, 正文保持默认
internal val NeriTypography = Typography().let { base ->
    base.copy(
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Medium),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Medium),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Medium),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Medium)
    )
}
// popups and menus read extraSmall; 4dp reads as a hard rectangle at modern densities
private val NeriShapes = Shapes(extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(12.dp))
private const val ThemeColorTransitionDurationMs = 420

/**
 * Every new palette recomposes everything below the theme, because Material keeps its colours in a
 * static composition local. Colour can step at film rate without anyone seeing it, so the frames
 * in between stay free for whatever is actually moving.
 */
internal const val ThemeColorStepNanos = 40_000_000L

internal val LocalNeriTargetColorScheme = staticCompositionLocalOf {
    lightColorScheme()
}

// 单色调色板的 primary 是纯黑白墨色, 依赖彩色强调色的界面需要知道这是有意为之而非取色失败
internal val LocalNeriMonochromePalette = staticCompositionLocalOf { false }

@Composable
fun NeriTheme(
    followSystemDark: Boolean,
    forceDark: Boolean,
    dynamicColor: Boolean,
    seedColorHex: String,
    paletteStyle: PaletteStyle = PaletteStyle.TonalSpot,
    colorSpec: ColorSpec.SpecVersion = ColorSpec.SpecVersion.Default,
    systemDark: Boolean? = null,
    uiStyle: UiStyle = UiStyle.Material,
    liquidGlass: Boolean = false,
    enhancedEffects: Boolean = false,
    animateColors: Boolean = true,
    colorsHidden: () -> Boolean = { false },
    neutralSurfaces: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current

    val isDark = when {
        forceDark -> true
        followSystemDark -> systemDark ?: isSystemInDarkTheme()
        else -> false
    }

    val useSystemDynamicColor = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val seed = remember(seedColorHex) { seedColorOf(seedColorHex) }
    // 黑白灰封面的色相不可信, 按调色风格硬补色度会染成紫色
    val effectivePaletteStyle = resolveSeedPaletteStyle(seed, paletteStyle)
    val accentColorScheme: ColorScheme = if (useSystemDynamicColor) {
        remember(context, LocalConfiguration.current, isDark) {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
    } else {
        remember(seed, isDark, paletteStyle, colorSpec) {
            AppSeedPalettes.scheme(seed, SeedPaletteVariant(isDark, paletteStyle, colorSpec))
        }
    }
    val monochromePalette = !useSystemDynamicColor && effectivePaletteStyle == PaletteStyle.Monochrome
    val targetColorScheme = remember(accentColorScheme, uiStyle, isDark, neutralSurfaces) {
        if (uiStyle == UiStyle.Clean && neutralSurfaces) {
            cleanColorScheme(accentColorScheme, isDark)
        } else {
            accentColorScheme
        }
    }
    val colorScheme = if (animateColors) {
        animateColorScheme(targetColorScheme, isDark, colorsHidden)
    } else {
        targetColorScheme
    }
    val baseTokens = neriDesignTokensFor(uiStyle)
    val designTokens = remember(baseTokens, liquidGlass, enhancedEffects) {
        baseTokens.copy(
            liquidGlass = liquidGlass && uiStyle == UiStyle.Clean,
            enhancedEffects = enhancedEffects && uiStyle == UiStyle.Clean
        )
    }

    CompositionLocalProvider(
        LocalNeriTargetColorScheme provides targetColorScheme,
        LocalNeriMonochromePalette provides monochromePalette,
        LocalNeriDesign provides designTokens
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = rememberNeriTypography(uiStyle),
            shapes = if (uiStyle == UiStyle.Clean) CleanShapes else NeriShapes
        ) {
            // one provider for both styles: branching around content() would remount the
            // whole app (and its NavController) whenever the style changes
            val materialIndication = LocalIndication.current
            val highlight = rememberUpdatedState(colorScheme.onSurface)
            val cleanIndication = remember { CleanPressIndication(highlight) }
            CompositionLocalProvider(
                LocalIndication provides if (uiStyle == UiStyle.Clean) cleanIndication else materialIndication,
                // 少数只能用原生组件的地方也不再冒出水波纹
                LocalRippleConfiguration provides if (uiStyle == UiStyle.Clean) null else RippleConfiguration(),
                content = content
            )
        }
    }
}

/** 兜底非法 hex: 解析前归一, 避免坏值使 toColorInt 在主题组合期抛异常崩溃 */
internal fun seedColorOf(hex: String): Color =
    Color("#${ThemeDefaults.sanitizeSeedColorHex(hex)}".toColorInt())

private const val AchromaticSeedChromaThreshold = 0.06f

internal fun isAchromaticSeed(seed: Color): Boolean {
    val maxChannel = maxOf(seed.red, seed.green, seed.blue)
    val minChannel = minOf(seed.red, seed.green, seed.blue)
    return maxChannel - minChannel < AchromaticSeedChromaThreshold
}

internal fun resolveSeedPaletteStyle(seed: Color, requested: PaletteStyle): PaletteStyle =
    if (isAchromaticSeed(seed)) PaletteStyle.Monochrome else requested

private const val CoverSeedBlueHue = 218f
private const val CoverSeedDarkLightness = 0.28f
private const val CoverSeedDarkFloor = 0.06f
private const val CoverSeedGreyChroma = 0.12f

/**
 * Near-black or grey covers have no trustworthy hue; tinting from them yields a muddy pink or
 * purple accent with poor contrast. Such seeds are steered toward blue in proportion to how
 * dark or grey they are, so colourful covers keep their own accent untouched.
 */
internal fun biasCoverSeedTowardBlue(hex: String): String {
    val rgb = ThemeDefaults.sanitizeSeedColorHex(hex).toInt(16)
    val r = (rgb shr 16 and 0xFF) / 255f
    val g = (rgb shr 8 and 0xFF) / 255f
    val b = (rgb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val chroma = max - min
    val lightness = (max + min) / 2f
    val hue = when {
        chroma == 0f -> CoverSeedBlueHue
        max == r -> 60f * (((g - b) / chroma) % 6f)
        max == g -> 60f * ((b - r) / chroma + 2f)
        else -> 60f * ((r - g) / chroma + 4f)
    }.let { (it + 360f) % 360f }
    val saturation = if (chroma == 0f) 0f else chroma / (1f - kotlin.math.abs(2f * lightness - 1f))
    val darkWeight = ((CoverSeedDarkLightness - lightness) /
        (CoverSeedDarkLightness - CoverSeedDarkFloor)).coerceIn(0f, 1f)
    val greyWeight = ((CoverSeedGreyChroma - chroma) / CoverSeedGreyChroma).coerceIn(0f, 1f)
    val weight = maxOf(darkWeight, greyWeight)
    if (weight <= 0f) return hex
    val hueDelta = ((CoverSeedBlueHue - hue) % 360f + 540f) % 360f - 180f
    val biased = Color.hsl(
        hue = (hue + hueDelta * weight + 360f) % 360f,
        saturation = (saturation + (0.62f - saturation) * weight).coerceIn(0f, 1f),
        lightness = (lightness + (0.52f - lightness) * weight).coerceIn(0f, 1f)
    )
    return String.format(java.util.Locale.ROOT, "%06X", biased.toArgb() and 0xFFFFFF)
}

/**
 * [hidden] is asked once per new palette: nobody sees the transition then, so it is skipped.
 * It is skipped as well where [PaletteFadeBudget] finds a step longer than a frame, unless the
 * palette goes from light to dark or back.
 */
@Composable
internal fun animateColorScheme(target: ColorScheme, isDark: Boolean, hidden: () -> Boolean): ColorScheme {
    val clock = LocalPaletteClock.current
    val budget = remember(clock) { PaletteFadeBudget(clock) }
    val skip = remember(target, budget) {
        budget.newPalette(isDark)
        !budget.fades || Snapshot.withoutReadObservation(hidden)
    }
    SideEffect { budget.recomposed() }
    // 所有色值共用同一条时间曲线，快速切歌时从上一次显示的颜色接着过渡
    var previousFrame by remember { mutableLongStateOf(AnimationConstants.UnspecifiedTime) }
    val shown = produceState(initialValue = target, target, skip) {
        val start = value
        if (skip || start === target) {
            budget.arrived()
            value = target
            previousFrame = AnimationConstants.UnspecifiedTime
            return@produceState
        }
        val progress = AnimationState(initialValue = 0f, lastFrameTimeNanos = previousFrame)
        var lastStep = previousFrame
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(ThemeColorTransitionDurationMs, easing = FastOutSlowInEasing),
            sequentialAnimation = true
        ) {
            previousFrame = lastFrameTimeNanos
            val fraction = value
            if (fraction >= 1f || !budget.fades) {
                budget.arrived()
                budget.paletteChanges()
                this@produceState.value = target
                cancelAnimation()
            } else if (lastStep == AnimationConstants.UnspecifiedTime) {
                lastStep = lastFrameTimeNanos
            } else if (lastFrameTimeNanos - lastStep >= ThemeColorStepNanos) {
                lastStep = lastFrameTimeNanos
                budget.paletteChanges()
                this@produceState.value = interpolateScheme(start, target, fraction)
            }
        }
        previousFrame = AnimationConstants.UnspecifiedTime
    }
    return if (skip) target else shown.value
}

private fun interpolateScheme(start: ColorScheme, target: ColorScheme, fraction: Float): ColorScheme {
    fun blend(from: Color, to: Color): Color =
        if (from == to || from == Color.Unspecified || to == Color.Unspecified) to
        else lerp(from, to, fraction)

    return target.copy(
        primary = blend(start.primary, target.primary),
        onPrimary = blend(start.onPrimary, target.onPrimary),
        primaryContainer = blend(start.primaryContainer, target.primaryContainer),
        onPrimaryContainer = blend(start.onPrimaryContainer, target.onPrimaryContainer),
        inversePrimary = blend(start.inversePrimary, target.inversePrimary),
        secondary = blend(start.secondary, target.secondary),
        onSecondary = blend(start.onSecondary, target.onSecondary),
        secondaryContainer = blend(start.secondaryContainer, target.secondaryContainer),
        onSecondaryContainer = blend(start.onSecondaryContainer, target.onSecondaryContainer),
        tertiary = blend(start.tertiary, target.tertiary),
        onTertiary = blend(start.onTertiary, target.onTertiary),
        tertiaryContainer = blend(start.tertiaryContainer, target.tertiaryContainer),
        onTertiaryContainer = blend(start.onTertiaryContainer, target.onTertiaryContainer),
        background = blend(start.background, target.background),
        onBackground = blend(start.onBackground, target.onBackground),
        surface = blend(start.surface, target.surface),
        onSurface = blend(start.onSurface, target.onSurface),
        surfaceVariant = blend(start.surfaceVariant, target.surfaceVariant),
        onSurfaceVariant = blend(start.onSurfaceVariant, target.onSurfaceVariant),
        surfaceTint = blend(start.surfaceTint, target.surfaceTint),
        inverseSurface = blend(start.inverseSurface, target.inverseSurface),
        inverseOnSurface = blend(start.inverseOnSurface, target.inverseOnSurface),
        error = blend(start.error, target.error),
        onError = blend(start.onError, target.onError),
        errorContainer = blend(start.errorContainer, target.errorContainer),
        onErrorContainer = blend(start.onErrorContainer, target.onErrorContainer),
        outline = blend(start.outline, target.outline),
        outlineVariant = blend(start.outlineVariant, target.outlineVariant),
        scrim = blend(start.scrim, target.scrim),
        surfaceBright = blend(start.surfaceBright, target.surfaceBright),
        surfaceDim = blend(start.surfaceDim, target.surfaceDim),
        surfaceContainer = blend(start.surfaceContainer, target.surfaceContainer),
        surfaceContainerHigh = blend(start.surfaceContainerHigh, target.surfaceContainerHigh),
        surfaceContainerHighest = blend(start.surfaceContainerHighest, target.surfaceContainerHighest),
        surfaceContainerLow = blend(start.surfaceContainerLow, target.surfaceContainerLow),
        surfaceContainerLowest = blend(start.surfaceContainerLowest, target.surfaceContainerLowest),
        primaryFixed = blend(start.primaryFixed, target.primaryFixed),
        primaryFixedDim = blend(start.primaryFixedDim, target.primaryFixedDim),
        onPrimaryFixed = blend(start.onPrimaryFixed, target.onPrimaryFixed),
        onPrimaryFixedVariant = blend(start.onPrimaryFixedVariant, target.onPrimaryFixedVariant),
        secondaryFixed = blend(start.secondaryFixed, target.secondaryFixed),
        secondaryFixedDim = blend(start.secondaryFixedDim, target.secondaryFixedDim),
        onSecondaryFixed = blend(start.onSecondaryFixed, target.onSecondaryFixed),
        onSecondaryFixedVariant = blend(start.onSecondaryFixedVariant, target.onSecondaryFixedVariant),
        tertiaryFixed = blend(start.tertiaryFixed, target.tertiaryFixed),
        tertiaryFixedDim = blend(start.tertiaryFixedDim, target.tertiaryFixedDim),
        onTertiaryFixed = blend(start.onTertiaryFixed, target.onTertiaryFixed),
        onTertiaryFixedVariant = blend(start.onTertiaryFixedVariant, target.onTertiaryFixedVariant)
    )
}
