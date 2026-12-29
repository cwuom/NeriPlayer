package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.appearance.AdvancedBlurQualityPreference
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository

/** 旋转和切换语言后还要保留的部分 */
internal class StartupMotionProgress(
    val touched: MutableState<Boolean>,
    val chosenPreset: MutableState<StartupMotionPreset?>,
    val scanPlayed: MutableState<Boolean>
)

/**
 * 动效方案
 *
 * 用户动手之前展示按这台设备推荐的方案，离开这一步时才写进设置；动过之后以实际设置为准
 */
@Stable
internal class StartupMotionState(
    val device: StartupDeviceSpec,
    private val scope: CoroutineScope,
    private val progress: StartupMotionProgress,
    private val storedConfig: State<StartupMotionConfig>,
    private val write: suspend (StartupMotionConfig) -> Unit
) {
    val recommendation: StartupMotionRecommendation = recommendStartupMotion(device)

    /** 设置里现在生效的方案 */
    val stored: StartupMotionConfig get() = storedConfig.value

    var scanPlayed: Boolean by progress.scanPlayed
    private var pending by mutableStateOf<StartupMotionConfig?>(null)

    val shown: StartupMotionConfig
        get() = if (progress.touched.value) pending ?: stored else startupMotionConfigFor(recommendation.preset, device)

    val preset: StartupMotionPreset?
        get() = if (progress.touched.value) {
            matchStartupMotionPreset(shown, device, preferred = progress.chosenPreset.value)
        } else {
            recommendation.preset
        }

    fun choose(preset: StartupMotionPreset) {
        progress.chosenPreset.value = preset
        apply(startupMotionConfigFor(preset, device))
    }

    fun apply(config: StartupMotionConfig) {
        progress.touched.value = true
        pending = config
        scope.launch { runCatching { write(config) }.onFailure { pending = null } }
    }

    /** 没有动过就按推荐的写入 */
    fun confirm() {
        if (!progress.touched.value) apply(shown)
    }

    /** 存好了就不再用预览盖住设置；选回本来就在用的方案时设置不会变，所以两边都要看 */
    internal suspend fun followStored() = snapshotFlow { pending to stored }.collect { (shown, written) ->
        if (shown == written) pending = null
    }
}

@Composable
internal fun rememberStartupMotionState(repo: SettingsRepository, autoSettings: AutoSettingsRepository): StartupMotionState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stored = rememberStoredMotionConfig(repo)
    val progress = StartupMotionProgress(
        touched = rememberSaveable { mutableStateOf(false) },
        chosenPreset = rememberSaveable { mutableStateOf<StartupMotionPreset?>(null) },
        scanPlayed = rememberSaveable { mutableStateOf(false) }
    )
    val state = remember(context, repo) {
        // 设备信息只读一次，推荐方案在本机算出来
        StartupMotionState(readStartupDeviceSpec(context), scope, progress, stored) { it.writeTo(repo, autoSettings) }
    }
    LaunchedEffect(state) { state.followStored() }
    return state
}

@Composable
private fun rememberStoredMotionConfig(repo: SettingsRepository): State<StartupMotionConfig> {
    val context = LocalContext.current
    val initialQuality = remember(context) { AdvancedBlurQualityPreference.defaultForCurrentDevice(context) }
    val advancedBlur by repo.advancedBlurEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val enhancedAdvancedBlur by repo.enhancedAdvancedBlurEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val advancedBlurQuality by repo.advancedBlurQualityFlow.collectAsStateWithLifecycle(initialValue = initialQuality)
    val liquidGlass by repo.liquidGlassEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val enhancedEffects by repo.enhancedVisualEffectsEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val dynamicBackground by repo.nowPlayingDynamicBackgroundEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val audioReactive by repo.nowPlayingAudioReactiveEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val lyricBlur by repo.lyricBlurEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val highRefreshRate by repo.preferHighRefreshRateFlow.collectAsStateWithLifecycle(initialValue = true)
    return rememberUpdatedState(
        StartupMotionConfig(
            advancedBlur = advancedBlur,
            enhancedAdvancedBlur = enhancedAdvancedBlur,
            advancedBlurQuality = advancedBlurQuality,
            liquidGlass = liquidGlass,
            enhancedVisualEffects = enhancedEffects,
            nowPlayingDynamicBackground = dynamicBackground,
            nowPlayingAudioReactive = audioReactive,
            lyricBlur = lyricBlur,
            preferHighRefreshRate = highRefreshRate
        )
    )
}

private suspend fun StartupMotionConfig.writeTo(repo: SettingsRepository, autoSettings: AutoSettingsRepository) {
    repo.setAdvancedBlurEnabled(advancedBlur)
    repo.setEnhancedAdvancedBlurEnabled(enhancedAdvancedBlur)
    repo.setPresetAdvancedBlurQuality(advancedBlurQuality)
    repo.setLiquidGlassEnabled(liquidGlass)
    autoSettings.setEnhancedVisualEffectsEnabled(enhancedVisualEffects)
    repo.setNowPlayingDynamicBackgroundEnabled(nowPlayingDynamicBackground)
    repo.setNowPlayingAudioReactiveEnabled(nowPlayingAudioReactive)
    repo.setLyricBlurEnabled(lyricBlur)
    autoSettings.setPreferHighRefreshRate(preferHighRefreshRate)
}
