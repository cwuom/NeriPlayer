package moe.ouom.neriplayer.ui

import moe.ouom.neriplayer.core.download.TrafficRiskDownloadRequest
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.settings.appearance.ThemeDefaults
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassController
import moe.ouom.neriplayer.ui.effect.glass.isAdvancedGlassBackendSupported
import moe.ouom.neriplayer.ui.effect.glass.rememberAdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.effect.glass.rememberVisualEffectsDeviceProfile
import moe.ouom.neriplayer.ui.playback.visual.resolveActiveCoverSeedHex
import moe.ouom.neriplayer.ui.theme.biasCoverSeedTowardBlue
import kotlin.math.abs

/**
 * 明暗与背景透明度先在界面上生效再异步写入；偏好读回相同值后清掉待定值，
 * 之后以持久偏好为准
 */
@Composable
internal fun PendingAppearanceWriteEffects(
    prefs: NeriAppPreferences,
    themeReveal: AppThemeRevealState,
    pendingBackgroundImageAlphaState: MutableState<Float?>
) {
    LaunchedEffect(prefs.storedFollowSystemDark, themeReveal.pendingFollowSystemDark) {
        if (themeReveal.pendingFollowSystemDark != null && themeReveal.pendingFollowSystemDark == prefs.storedFollowSystemDark) {
            themeReveal.pendingFollowSystemDark = null
        }
    }
    LaunchedEffect(prefs.backgroundImageAlpha, pendingBackgroundImageAlphaState.value) {
        if (
            pendingBackgroundImageAlphaState.value != null &&
            abs((pendingBackgroundImageAlphaState.value ?: prefs.backgroundImageAlpha) - prefs.backgroundImageAlpha) < 0.001f
        ) {
            pendingBackgroundImageAlphaState.value = null
        }
    }

    LaunchedEffect(prefs.storedForceDark, themeReveal.pendingForceDark) {
        if (themeReveal.pendingForceDark != null && themeReveal.pendingForceDark == prefs.storedForceDark) {
            themeReveal.pendingForceDark = null
        }
    }
}

/** 玻璃效果的采样层与控制器；液态玻璃和增强特效只在简洁风格且设备允许时启用 */
internal data class AppGlassEffects(
    val backgroundBackdrop: AdvancedGlassBackdrop,
    val contentBackdrop: AdvancedGlassBackdrop,
    val controller: AdvancedGlassController,
    val enhancedVisualEffectsActive: Boolean
)

@Composable
internal fun rememberAppGlassEffects(
    prefs: NeriAppPreferences,
    style: AppStylePreferences
): AppGlassEffects {
    val backgroundGlassBackdrop = rememberAdvancedGlassBackdrop()
    val contentGlassBackdrop = rememberAdvancedGlassBackdrop()
    val visualEffectsDeviceProfile = rememberVisualEffectsDeviceProfile()
    val liquidGlassRequested = style.uiStyle == UiStyle.Clean && style.liquidGlassEnabled &&
        visualEffectsDeviceProfile.liquidGlassAllowed(prefs.advancedBlurQuality)
    val enhancedVisualEffectsActive = style.uiStyle == UiStyle.Clean && style.enhancedVisualEffectsEnabled &&
        visualEffectsDeviceProfile.enhancedVisualEffectsAllowed
    val advancedGlassController = remember(
        prefs.advancedBlurEnabled,
        prefs.enhancedAdvancedBlurEnabled,
        prefs.enhancedAdvancedBlurRadiusDp,
        prefs.advancedBlurQuality,
        liquidGlassRequested
    ) {
        AdvancedGlassController(
            sdkInt = Build.VERSION.SDK_INT,
            advancedBlurEnabled = prefs.advancedBlurEnabled,
            enhancedAdvancedBlurEnabled = prefs.enhancedAdvancedBlurEnabled,
            backendReady = isAdvancedGlassBackendSupported(Build.VERSION.SDK_INT),
            enhancedAdvancedBlurRadiusDp = prefs.enhancedAdvancedBlurRadiusDp,
            advancedBlurQuality = prefs.advancedBlurQuality,
            liquidGlassRequested = liquidGlassRequested
        )
    }
    return AppGlassEffects(
        backgroundBackdrop = backgroundGlassBackdrop,
        contentBackdrop = contentGlassBackdrop,
        controller = advancedGlassController,
        enhancedVisualEffectsActive = enhancedVisualEffectsActive
    )
}

/** 主题种子色：动态取色时优先用当前封面的样本色，没有封面时才交给系统动态配色 */
internal data class AppThemeSeed(
    val activeCoverSeedHex: String?,
    val seedHex: String,
    val useSystemDynamic: Boolean
)

internal fun resolveAppThemeSeed(
    visual: AppPlaybackVisual,
    prefs: NeriAppPreferences
): AppThemeSeed {
    val coverSeed = visual.coverSeedState.value
    val activeCoverSeedHex = resolveActiveCoverSeedHex(
        visualCoverUrl = visual.coverUrl,
        sampledCoverUrl = coverSeed?.coverUrl,
        sampledSeedHex = coverSeed?.seedHex,
        currentSongKey = visual.songVisualKey,
        sampledSongKey = coverSeed?.songKey
    )?.let(::biasCoverSeedTowardBlue)
    val effectiveSeedHex = if (prefs.dynamicColorEnabled) {
        activeCoverSeedHex ?: prefs.themeSeedColor
    } else {
        prefs.themeSeedColor
    }
    val useSystemDynamic =
        prefs.dynamicColorEnabled && activeCoverSeedHex == null && visual.coverUrl == null
    return AppThemeSeed(
        activeCoverSeedHex = activeCoverSeedHex,
        seedHex = effectiveSeedHex,
        useSystemDynamic = useSystemDynamic
    )
}

/** 取色调色板与配色规范；偏好里存的是名称，读取时按默认值归一 */
internal data class AppThemePalette(
    val paletteStyle: PaletteStyle,
    val colorSpec: ColorSpec.SpecVersion
)

@Composable
internal fun rememberAppThemePalette(prefs: NeriAppPreferences): AppThemePalette {
    val themePaletteStyle = remember(prefs.themePaletteStyleValue) {
        PaletteStyle.valueOf(ThemeDefaults.normalizePaletteStyle(prefs.themePaletteStyleValue))
    }
    val themeColorSpec = remember(prefs.themeColorSpecValue) {
        ColorSpec.SpecVersion.valueOf(ThemeDefaults.normalizeColorSpec(prefs.themeColorSpecValue))
    }
    return AppThemePalette(themePaletteStyle, themeColorSpec)
}

/** 下载管理器发出的流量风险确认请求；确认或取消后由弹窗清空 */
@Composable
internal fun rememberTrafficRiskDownloadRequestState(): MutableState<TrafficRiskDownloadRequest?> {
    val pendingTrafficRiskDownloadRequest = remember {
        mutableStateOf<TrafficRiskDownloadRequest?>(null)
    }
    LaunchedEffect(Unit) {
        GlobalDownloadManager.trafficRiskDownloadRequests.collect { request ->
            pendingTrafficRiskDownloadRequest.value = request
        }
    }
    return pendingTrafficRiskDownloadRequest
}

/** 拖动透明度滑块时先用预览值，写入落盘前不回跳 */
internal fun resolveEffectiveBackgroundImageAlpha(pendingAlpha: Float?, storedAlpha: Float): Float =
    pendingAlpha ?: storedAlpha
