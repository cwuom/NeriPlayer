package moe.ouom.neriplayer.ui.playback.visual

import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import moe.ouom.neriplayer.ui.component.focus.focusOverlay
import moe.ouom.neriplayer.ui.component.focus.rememberPageInputMode
import moe.ouom.neriplayer.ui.navigation.LocalPredictiveBackPreviewEnabled
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.unit.dp
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.component.common.PredictiveDismissHandler
import moe.ouom.neriplayer.ui.component.common.PredictiveDismissState
import moe.ouom.neriplayer.ui.component.common.blockUnderlyingTouches
import moe.ouom.neriplayer.ui.component.common.predictiveDismissTransform
import moe.ouom.neriplayer.ui.component.common.rememberPredictiveDismissState
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import moe.ouom.neriplayer.ui.animation.PreparedContentHost
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.colorOver
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.util.media.RetainedPlaybackCoverBitmapCache
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.mod.manifest.ModEffect
import moe.ouom.neriplayer.mod.manifest.ModTheme
import moe.ouom.neriplayer.ui.playback.visual.mod.ModPlayerLayers
import moe.ouom.neriplayer.ui.util.hasKnownEmptyLocalCover
import moe.ouom.neriplayer.util.platform.PHONE_SMALLEST_SCREEN_WIDTH_DP

internal data class NowPlayingOverlayCover(
    val url: String?,
    val songKey: String?,
    val song: SongItem?,
    val assetRefreshKey: Int,
    val assetRefresh: NowPlayingCoverAssetRefresh? = null
) {
    val clearCover: Boolean get() = song.hasKnownEmptyLocalCover()

    /** 每次回到前台都变：上次没取到颜色的封面借它再试，取到过的直接用缓存 */
    val retryKey: Int get() = assetRefresh?.foregroundToken ?: 0
}

internal data class NowPlayingOverlayTheme(
    val dynamicColorEnabled: Boolean,
    val activeCoverSeedHex: String?,
    val seedColorHex: String,
    val paletteStyle: PaletteStyle,
    val colorSpec: ColorSpec.SpecVersion,
    val uiStyle: UiStyle = UiStyle.Material,
    val liquidGlass: Boolean = false,
    val enhancedEffects: Boolean = false,
    val mod: ModTheme? = null
)

internal data class NowPlayingThemeSelection(
    val seedColorHex: String,
    val useSystemDynamic: Boolean
)

internal fun selectNowPlayingOverlayTheme(
    theme: NowPlayingOverlayTheme,
    coverUrl: String?
): NowPlayingThemeSelection = theme.mod?.colorOver(theme.activeCoverSeedHex)
    ?.let { NowPlayingThemeSelection(it, useSystemDynamic = false) }
    ?: selectOwnOverlayTheme(theme, coverUrl)

private fun selectOwnOverlayTheme(
    theme: NowPlayingOverlayTheme,
    coverUrl: String?
): NowPlayingThemeSelection = NowPlayingThemeSelection(
    seedColorHex = if (theme.dynamicColorEnabled) {
        theme.activeCoverSeedHex ?: theme.seedColorHex
    } else {
        theme.seedColorHex
    },
    useSystemDynamic = theme.dynamicColorEnabled &&
        theme.activeCoverSeedHex == null && coverUrl == null
)

internal data class NowPlayingOverlayBackground(
    val blurEnabled: Boolean,
    val blurAmount: Float,
    val blurDarken: Float,
    val dynamicEnabled: Boolean,
    val offlineMode: Boolean
)

internal fun releaseNowPlayingInputSession(
    focusManager: FocusManager?,
    textToolbar: TextToolbar,
    keyboardController: SoftwareKeyboardController?
) {
    // 先结束底层输入会话，再关闭独立的系统选择菜单和键盘
    focusManager?.clearFocus(force = true)
    textToolbar.hide()
    keyboardController?.hide()
}

internal fun resolveNowPlayingOverlayArtwork(
    songKey: String?,
    flight: SharedCoverFlightState?,
    clearCover: Boolean = false
): ImageBitmap? {
    if (clearCover) {
        flight?.clearArtwork()
        return null
    }
    return RetainedPlaybackCoverBitmapCache.getLatestForOwner(songKey)?.bitmap
        ?: flight?.miniCoverBitmap
}

internal fun shouldUseNowPlayingContainerMorph(
    smallestScreenWidthDp: Int
): Boolean = smallestScreenWidthDp < PHONE_SMALLEST_SCREEN_WIDTH_DP

/** 播放页出现之前要不要先组合好；[isQuiet] 为 false 时先不占用主线程 */
@Stable
internal class NowPlayingPreparation(
    val enabled: Boolean = false,
    val isQuiet: () -> Boolean = { true }
)

private const val NOW_PLAYING_PREPARE_DELAY_MS = 900L

// 平板的整页很高，起步要快、收尾要慢，手指一松就看得到它在走
private const val TabletOpenMillis = 350
private const val TabletCloseMillis = 250

/**
 * 手机和平板的播放页用不同的外壳做开关动画。换外壳会重建整个播放页，打开的面板和正在编辑的内容都会丢，
 * 所以折叠或展开屏幕时先沿用原来的外壳，等播放页关闭、动画放完再换
 */
private class NowPlayingHostChoice(private var containerMorph: Boolean) {
    /** 播放页还在画面上，包括正在放关闭动画 */
    var drawn by mutableStateOf(false)

    fun resolve(wantsContainerMorph: Boolean): Boolean {
        if (containerMorph != wantsContainerMorph && !drawn) containerMorph = wantsContainerMorph
        return containerMorph
    }
}

@Composable
internal fun AppNowPlayingOverlay(
    shown: () -> Boolean,
    cover: NowPlayingOverlayCover,
    queueFlow: StateFlow<List<SongItem>>,
    theme: NowPlayingOverlayTheme,
    background: NowPlayingOverlayBackground,
    onVisibilityChanged: (Boolean) -> Unit,
    onClose: () -> Unit,
    dismissState: PredictiveDismissState = rememberPredictiveDismissState(),
    preparation: NowPlayingPreparation = remember { NowPlayingPreparation() },
    content: @Composable () -> Unit
) {
    val visible = shown()
    val latestOnVisibilityChanged by rememberUpdatedState(onVisibilityChanged)
    val focusManager = LocalFocusManager.current
    val inputModeManager = LocalInputModeManager.current
    val textToolbar = LocalTextToolbar.current
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(visible) {
        if (visible) {
            dismissState.reset()
            // 用旋钮或键盘操作时焦点直接交给播放页，先清掉的话关闭后回不到原来那一项
            val touching = inputModeManager.inputMode == InputMode.Touch
            releaseNowPlayingInputSession(focusManager.takeIf { touching }, textToolbar, keyboardController)
        }
    }
    val wantsContainerMorph = shouldUseNowPlayingContainerMorph(
        smallestScreenWidthDp = LocalConfiguration.current.smallestScreenWidthDp
    )
    val hostChoice = remember { NowPlayingHostChoice(wantsContainerMorph) }
    val useContainerMorph = hostChoice.resolve(wantsContainerMorph)
    val sharedCoverFlight = LocalSharedCoverFlight.current
    val overlayBody: @Composable () -> Unit = {
        DisposableEffect(Unit) {
            latestOnVisibilityChanged(true)
            onDispose {
                latestOnVisibilityChanged(false)
            }
        }
        val themeSelection = selectNowPlayingOverlayTheme(theme, cover.url)
        NeriTheme(
            followSystemDark = false,
            forceDark = true,
            dynamicColor = themeSelection.useSystemDynamic,
            seedColorHex = themeSelection.seedColorHex,
            paletteStyle = theme.paletteStyle,
            colorSpec = theme.colorSpec,
            uiStyle = theme.uiStyle,
            liquidGlass = theme.liquidGlass,
            enhancedEffects = theme.enhancedEffects,
            // text sits on the cover-tinted backdrop, so keep the cover palette instead of greys
            neutralSurfaces = false
        ) {
            PredictiveDismissHandler(state = dismissState, onDismiss = onClose)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // phone morphs own the back preview, while tablets keep the default transform
                    .then(if (useContainerMorph) Modifier else Modifier.predictiveDismissTransform(dismissState))
                    .focusOverlay(visible)
                    .blockUnderlyingTouches()
            ) {
                NowPlayingBackdrop(
                    NowPlayingBackdropRequest(cover, queueFlow, background)
                )
                ModPlayerLayers(ModEffect.SLOT_BACKDROP)

                CompositionLocalProvider(
                    LocalMiniPlayerHeight provides 0.dp,
                    LocalInputModeManager provides rememberPageInputMode { !shown() }
                ) {
                    content()
                }
                ModPlayerLayers(ModEffect.SLOT_OVERLAY)
            }
        }
    }
    if (useContainerMorph) {
        val backPreviewEnabled = LocalPredictiveBackPreviewEnabled.current
        val morph = rememberNowPlayingMorphState(
            visible = visible,
            flight = sharedCoverFlight,
            artwork = { resolveNowPlayingOverlayArtwork(cover.songKey, sharedCoverFlight, cover.clearCover) },
            backProgress = {
                if (backPreviewEnabled) {
                    FastOutLinearInEasing.transform(dismissState.progress.coerceIn(0f, 1f))
                } else 0f
            }
        )
        DisposableEffect(morph.mounted) {
            hostChoice.drawn = morph.mounted
            onDispose { hostChoice.drawn = false }
        }
        PreparedContentHost(
            shown = { morph.mounted },
            prepares = preparation.enabled,
            prepareKey = cover.songKey,
            isQuiet = preparation.isQuiet,
            startDelayMillis = NOW_PLAYING_PREPARE_DELAY_MS
        ) {
            NowPlayingContainerMorph(
                morph = morph,
                flight = sharedCoverFlight,
                capsuleInWindow = { sharedCoverFlight?.miniPlayerContainerBounds },
                cardColor = remember(theme.activeCoverSeedHex) {
                    nowPlayingMorphCardColor(theme.activeCoverSeedHex)
                },
                content = overlayBody
            )
        }
        return
    }
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(
            animationSpec = tween(TabletOpenMillis, easing = NeriMotion.EmphasizedDecelerate),
            initialOffsetY = { fullHeight -> fullHeight }
        ) + fadeIn(animationSpec = tween(durationMillis = 150)),
        exit = slideOutVertically(
            animationSpec = tween(TabletCloseMillis, easing = NeriMotion.EmphasizedAccelerateSoft),
            targetOffsetY = { fullHeight -> fullHeight }
        ) + fadeOut(animationSpec = tween(durationMillis = 150))
    ) {
        DisposableEffect(Unit) {
            hostChoice.drawn = true
            onDispose { hostChoice.drawn = false }
        }
        overlayBody()
    }
}
