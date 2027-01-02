package moe.ouom.neriplayer.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.TrafficRiskDownloadRequest
import moe.ouom.neriplayer.core.download.quality.DownloadQualityQuestions
import moe.ouom.neriplayer.core.download.quality.DownloadQualityRequest
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.appearance.ThemeDefaults
import moe.ouom.neriplayer.mod.manifest.ModTheme
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassController
import moe.ouom.neriplayer.ui.effect.glass.adaptive.AdaptiveBlurEffect
import moe.ouom.neriplayer.ui.effect.glass.adaptive.AdaptiveBlurQuality
import moe.ouom.neriplayer.ui.effect.glass.adaptive.BlurConditions
import moe.ouom.neriplayer.ui.effect.glass.isAdvancedGlassBackendSupported
import moe.ouom.neriplayer.ui.effect.glass.rememberAdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.effect.glass.rememberVisualEffectsDeviceProfile
import moe.ouom.neriplayer.ui.playback.visual.PlaybackCoverSeed
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalModVisuals
import moe.ouom.neriplayer.ui.playback.visual.resolveActiveCoverSeedHex
import moe.ouom.neriplayer.ui.theme.biasCoverSeedTowardBlue
import moe.ouom.neriplayer.util.media.CoverArtColorCache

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
@Stable
internal data class AppGlassEffects(
    val backgroundBackdrop: AdvancedGlassBackdrop,
    val contentBackdrop: AdvancedGlassBackdrop,
    val controller: AdvancedGlassController,
    val enhancedVisualEffectsActive: Boolean
)

@Composable
internal fun rememberAppGlassEffects(
    prefs: NeriAppPreferences,
    style: AppStylePreferences,
    nowPlaying: AppNowPlayingState
): AppGlassEffects {
    val backgroundGlassBackdrop = rememberAdvancedGlassBackdrop()
    val contentGlassBackdrop = rememberAdvancedGlassBackdrop()
    val visualEffectsDeviceProfile = rememberVisualEffectsDeviceProfile()
    val liquidGlassRequested = style.uiStyle == UiStyle.Clean && style.liquidGlassEnabled &&
        visualEffectsDeviceProfile.liquidGlassAllowed(prefs.advancedBlurQuality)
    val enhancedVisualEffectsActive = style.uiStyle == UiStyle.Clean && style.enhancedVisualEffectsEnabled &&
        visualEffectsDeviceProfile.enhancedVisualEffectsAllowed
    val blurConditions = BlurConditions(
        storedQuality = prefs.advancedBlurQuality,
        chosenByUser = prefs.advancedBlurQualityChosen,
        lens = liquidGlassRequested,
        enhanced = prefs.enhancedAdvancedBlurEnabled,
        powerPressure = visualEffectsDeviceProfile.powerSaveMode || visualEffectsDeviceProfile.thermalThrottling
    )
    val context = LocalContext.current
    val adaptiveBlur = remember { AdaptiveBlurQuality.shared(context) }
    val blurQuality = adaptiveBlur.qualityFor(blurConditions)
    AdaptiveBlurEffect(adaptiveBlur, blurConditions) {
        // 播放页盖住时下面的模糊没有画，量到的是播放页自己
        val covered = nowPlaying.show || nowPlaying.overlayMounted
        !covered && (backgroundGlassBackdrop.hasActiveBlur || contentGlassBackdrop.hasActiveBlur)
    }
    val advancedGlassController = remember(
        prefs.advancedBlurEnabled,
        prefs.enhancedAdvancedBlurEnabled,
        prefs.enhancedAdvancedBlurRadiusDp,
        blurQuality,
        liquidGlassRequested
    ) {
        AdvancedGlassController(
            sdkInt = Build.VERSION.SDK_INT,
            advancedBlurEnabled = prefs.advancedBlurEnabled,
            enhancedAdvancedBlurEnabled = prefs.enhancedAdvancedBlurEnabled,
            backendReady = isAdvancedGlassBackendSupported(Build.VERSION.SDK_INT),
            enhancedAdvancedBlurRadiusDp = prefs.enhancedAdvancedBlurRadiusDp,
            advancedBlurQuality = blurQuality,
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

/** 选种子色的输入；[appliedCoverSeedHex] 是上一次提交到界面的封面种子色 */
internal data class AppThemeSeedInput(
    val dynamicColorEnabled: Boolean,
    val defaultSeedHex: String,
    val visualCoverUrl: String?,
    val currentSongKey: String?,
    val sampledSeed: PlaybackCoverSeed?,
    val appliedCoverSeedHex: String?
)

/** 只在组合提交后记录，读取它不需要触发重组 */
private class AppliedCoverSeed {
    var seedHex: String? = null
}

@Composable
internal fun rememberAppThemeSeed(
    visual: AppPlaybackVisual,
    dynamicColorEnabled: Boolean,
    defaultSeedHex: String,
    peekCoverSeedHex: (String) -> String? = ::peekCachedCoverSeedHex
): AppThemeSeed {
    val applied = remember { AppliedCoverSeed() }
    val themeSeed = resolveAppThemeSeed(
        AppThemeSeedInput(
            dynamicColorEnabled = dynamicColorEnabled,
            defaultSeedHex = defaultSeedHex,
            visualCoverUrl = visual.coverUrl,
            currentSongKey = visual.songVisualKey,
            sampledSeed = visual.coverSeedState.value,
            appliedCoverSeedHex = applied.seedHex
        ),
        peekCoverSeedHex
    )
    SideEffect { applied.seedHex = themeSeed.activeCoverSeedHex }
    return themeSeed.withMod(LocalModVisuals.current?.appearance?.theme)
}

/** 模组的颜色代替用户选的那个；模组说可以跟随封面时，封面取到颜色就用封面的 */
internal fun AppThemeSeed.withMod(theme: ModTheme?): AppThemeSeed {
    val color = theme?.colorOver(activeCoverSeedHex) ?: return this
    return copy(seedHex = color, useSystemDynamic = false)
}

/** 现在该用的颜色，跟随封面而且已经取到时为空 */
internal fun ModTheme.colorOver(coverSeedHex: String?): String? = seedHex.takeUnless { followCover && coverSeedHex != null }

private fun peekCachedCoverSeedHex(coverUrl: String): String? =
    CoverArtColorCache.peek(coverUrl)?.seedHex

internal fun resolveAppThemeSeed(
    input: AppThemeSeedInput,
    peekCoverSeedHex: (String) -> String?
): AppThemeSeed {
    val activeCoverSeedHex = resolveThemeCoverSeedHex(input, peekCoverSeedHex)
    val effectiveSeedHex = if (input.dynamicColorEnabled) {
        activeCoverSeedHex ?: input.defaultSeedHex
    } else {
        input.defaultSeedHex
    }
    val useSystemDynamic =
        input.dynamicColorEnabled && activeCoverSeedHex == null && input.visualCoverUrl == null
    return AppThemeSeed(
        activeCoverSeedHex = activeCoverSeedHex,
        seedHex = effectiveSeedHex,
        useSystemDynamic = useSystemDynamic
    )
}

private fun resolveThemeCoverSeedHex(
    input: AppThemeSeedInput,
    peekCoverSeedHex: (String) -> String?
): String? {
    val sampled = input.sampledSeed
    resolveActiveCoverSeedHex(
        visualCoverUrl = input.visualCoverUrl,
        sampledCoverUrl = sampled?.coverUrl,
        sampledSeedHex = sampled?.seedHex,
        currentSongKey = input.currentSongKey,
        sampledSongKey = sampled?.songKey
    )?.let { return biasCoverSeedTowardBlue(it) }
    val coverUrl = input.visualCoverUrl
    if (!input.dynamicColorEnabled || coverUrl == null) return null
    // 取色效果要晚一帧才写入样本；缓存命中时当帧就用，新挂载的播放页不必从默认色过渡
    peekCoverSeedHex(coverUrl)?.let { return biasCoverSeedTowardBlue(it) }
    // 还留着上一首的样本说明新样本在加载，先沿用已生效的封面色而不是闪回默认色；
    // 加载失败时取色效果会清掉样本，这里随之释放
    return input.appliedCoverSeedHex.takeIf { sampled != null }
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
            // 上一个还没回答就先等着。直接换掉的话，前一次下载会悄悄没了
            snapshotFlow { pendingTrafficRiskDownloadRequest.value }.first { it == null }
            pendingTrafficRiskDownloadRequest.value = request
        }
    }
    return pendingTrafficRiskDownloadRequest
}

/** 等用户选音质的下载，一个一个来 */
@Composable
internal fun rememberDownloadQualityRequest(repo: SettingsRepository): DownloadQualityRequest? {
    LaunchedEffect(repo) {
        DownloadQualityQuestions.followSetting(repo.settingFlow(AutoSettingsSchema.download.downloadAskAudioQuality))
    }
    return DownloadQualityQuestions.requests.collectAsStateWithLifecycle().value.firstOrNull()
}

/** 拖动透明度滑块时先用预览值，写入落盘前不回跳 */
internal fun resolveEffectiveBackgroundImageAlpha(pendingAlpha: Float?, storedAlpha: Float): Float =
    pendingAlpha ?: storedAlpha
