package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayBackground
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayTheme
import moe.ouom.neriplayer.ui.resolveNowPlayingBackgroundMode

/** 播放和歌词两步里的示例播放器：底部的迷你播放器，和点开以后的完整播放页 */
@Stable
internal class StartupPlayerPreview(
    val source: StartupPreviewPlaybackSource,
    val cover: StartupPreviewCover?
) {
    val flight = SharedCoverFlightState()
    val anchor = StartupMiniPlayerAnchor()
    var expanded by mutableStateOf(false)
        private set
    var showsLyrics by mutableStateOf(false)

    fun expand(lyrics: Boolean) {
        showsLyrics = lyrics
        expanded = true
    }

    fun collapse() {
        expanded = false
    }

    /** 离开播放相关的步骤时收起并暂停，不在后台一直跑帧 */
    fun rest() {
        expanded = false
        source.setPlaying(false)
    }
}

@Composable
internal fun rememberStartupPlayerPreview(): StartupPlayerPreview {
    val texts = startupPreviewLyricTexts()
    val lyrics = remember(texts) { buildStartupPreviewLyrics(texts) }
    val cover = rememberStartupPreviewCover()
    val source = rememberStartupPreviewPlaybackSource(lyrics, cover)
    return remember(source, cover) { StartupPlayerPreview(source, cover) }
}

internal val StartupStep.showsPlayerPreview: Boolean
    get() = this == StartupStep.PlaybackControls || this == StartupStep.Lyrics

/** 浮在页面上的迷你播放器 */
@Composable
internal fun StartupPreviewMiniPlayer(state: StartupOnboardingState) {
    val preview = state.preview
    CompositionLocalProvider(LocalSharedCoverFlight provides preview.flight) {
        StartupFloatingMiniPlayerLayer(
            visible = state.navigator.current.showsPlayerPreview && !state.navigator.finishing,
            expanded = preview.expanded,
            cover = preview.cover,
            source = preview.source,
            anchor = preview.anchor,
            onExpand = state::openPlayerPreview
        )
    }
}

/** 点开以后的播放页；背景与取色沿用真实播放页的设置，动效步骤选的方案会直接体现在这里 */
@Composable
internal fun StartupPreviewPlayer(state: StartupOnboardingState, glass: StartupGlass) {
    val preview = state.preview
    val motion = state.motion.stored
    val coverBlurEnabled by state.repo.nowPlayingCoverBlurBackgroundEnabledFlow.collectAsStateWithLifecycle(false)
    val coverBlurAmount by state.repo.nowPlayingCoverBlurAmountFlow.collectAsStateWithLifecycle(1.5f)
    val coverBlurDarken by state.repo.nowPlayingCoverBlurDarkenFlow.collectAsStateWithLifecycle(0.2f)
    CompositionLocalProvider(LocalSharedCoverFlight provides preview.flight) {
        StartupNowPlayingPreviewHost(
            visible = preview.expanded && state.navigator.current.showsPlayerPreview,
            showLyrics = preview.showsLyrics,
            onShowLyricsChange = { preview.showsLyrics = it },
            onClose = preview::collapse,
            source = preview.source,
            cover = preview.cover,
            theme = previewTheme(state, glass),
            background = NowPlayingOverlayBackground(
                blurEnabled = coverBlurEnabled,
                blurAmount = coverBlurAmount,
                blurDarken = coverBlurDarken,
                dynamicEnabled = resolveNowPlayingBackgroundMode(
                    motion.nowPlayingDynamicBackground, coverBlurEnabled, motion.nowPlayingAudioReactive
                ).dynamic,
                offlineMode = false
            ),
            lyrics = previewLyrics(state),
            onLyricFontScaleChange = state.playback::changeFontScale
        )
    }
}

@Composable
private fun previewTheme(state: StartupOnboardingState, glass: StartupGlass): NowPlayingOverlayTheme {
    val inputs = state.appearance.inputs
    return NowPlayingOverlayTheme(
        dynamicColorEnabled = inputs.dynamicColor,
        activeCoverSeedHex = rememberStartupPreviewCoverSeed(state.preview.cover),
        seedColorHex = inputs.seedColorHex,
        paletteStyle = inputs.paletteStyle,
        colorSpec = inputs.colorSpec,
        uiStyle = state.appearance.uiStyle,
        liquidGlass = glass.controller.isLiquidGlassEnabled,
        enhancedEffects = glass.enhancedEffects
    )
}

@Composable
private fun previewLyrics(state: StartupOnboardingState): StartupPreviewLyricPreferences {
    val blurAmount by state.repo.lyricBlurAmountFlow.collectAsStateWithLifecycle(initialValue = 1.5f)
    val advanced by state.repo.advancedLyricsEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val translation by state.repo.showLyricTranslationFlow.collectAsStateWithLifecycle(initialValue = true)
    return StartupPreviewLyricPreferences(
        blurEnabled = state.motion.stored.lyricBlur,
        blurAmount = blurAmount,
        fontScales = state.playback.fontScales,
        advancedEnabled = advanced,
        showTranslation = translation
    )
}
