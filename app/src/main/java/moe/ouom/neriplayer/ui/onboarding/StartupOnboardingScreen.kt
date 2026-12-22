package moe.ouom.neriplayer.ui.onboarding

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassHost
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassNavigationHandoff
import moe.ouom.neriplayer.ui.effect.glass.captureAdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotionStyle
import moe.ouom.neriplayer.ui.theme.background.CustomBackground

private tailrec fun Context.findStartupActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findStartupActivity()
    else -> null
}

/** 初次设置；整个页面用正在选的主题、界面大小和背景图渲染，选什么马上看到什么 */
@Composable
fun StartupOnboardingScreen(
    disclaimerAccepted: Boolean = true,
    onAcceptDisclaimer: () -> Unit = {},
    initialUiStyle: UiStyle = UiStyle.Material,
    onLanguageChanged: (LanguageManager.Language) -> Unit = {}
) {
    val reveal = rememberStartupRevealController(LocalView.current.context.findStartupActivity())
    val state = rememberStartupOnboardingState(
        disclaimerAccepted, initialUiStyle, reveal, onAcceptDisclaimer, onLanguageChanged
    )
    val navigator = state.navigator
    BackHandler(
        enabled = navigator.canGoBack && !state.consent.policyOpen && !state.preview.expanded,
        onBack = state::back
    )
    val glass = rememberStartupGlass(state.repo, state.motion.stored, state.appearance.uiStyle)
    val steps = updateTransition(targetState = navigator.current, label = "startup_step")
    StartupStyleTheme(
        style = state.appearance.uiStyle,
        inputs = state.appearance.inputs,
        animateColors = !reveal.revealActive,
        liquidGlass = glass.controller.isLiquidGlassEnabled,
        enhancedEffects = glass.enhancedEffects
    ) {
        val clean = NeriDesign.isClean
        SideEffect { NeriMotionStyle.clean = clean }
        CompositionLocalProvider(
            LocalDensity provides startupPreviewDensity(state.personalization.uiScale),
            LocalHasCustomBackground provides state.personalization.hasBackground
        ) {
            StartupGlassHost(state, steps, glass) {
                StartupScene(state, steps, glass)
                StartupOnboardingDialogs(state)
                StartupCelebrationBurst(active = navigator.finishing, origin = navigator.celebrationOrigin)
                StartupRevealOverlay(reveal)
            }
        }
    }
}

@Composable
private fun startupPreviewDensity(scale: Float): Density {
    val fontScale = LocalDensity.current.fontScale
    val density = LocalResources.current.displayMetrics.density
    return remember(fontScale, density, scale) { Density(density * scale, fontScale) }
}

@Composable
private fun StartupGlassHost(
    state: StartupOnboardingState,
    steps: Transition<StartupStep>,
    glass: StartupGlass,
    content: @Composable () -> Unit
) {
    val owners = resolveStartupGlassNavigationOwners(steps.currentState, steps.targetState)
    AdvancedGlassHost(
        controller = glass.controller,
        backgroundBackdrop = glass.background,
        contentBackdrop = glass.content,
        activeNavigationOwners = owners,
        prewarmedNavigationOwners = owners,
        disableStretchOverscroll = state.personalization.hasBackground,
        content = content
    )
}

/** 从下往上：光斑和背景图、页面、迷你播放器、完整的隐私说明、播放页预览 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun StartupScene(state: StartupOnboardingState, steps: Transition<StartupStep>, glass: StartupGlass) {
    val viewport = remember { StartupSharedViewport() }
    SharedTransitionLayout(
        modifier = Modifier.fillMaxSize().onGloballyPositioned { viewport.layoutOffsetInRoot = it.positionInRoot() }
    ) {
        CompositionLocalProvider(LocalStartupSharedTransition provides this, LocalStartupPageViewport provides viewport) {
            AdvancedGlassNavigationHandoff(enabled = steps.isRunning) {
                Box(modifier = Modifier.fillMaxSize()) {
                    StartupBackdrop(state, Modifier.captureAdvancedGlassBackdrop(glass.background))
                    Box(modifier = Modifier.fillMaxSize().captureAdvancedGlassBackdrop(glass.content)) {
                        StartupPages(state, steps, glass)
                    }
                    StartupPreviewMiniPlayer(state)
                    StartupPolicy(state)
                    StartupPreviewPlayer(state, glass)
                }
            }
        }
    }
}

@Composable
private fun StartupBackdrop(state: StartupOnboardingState, modifier: Modifier) {
    val look = state.personalization
    Box(modifier = Modifier.fillMaxSize().then(modifier).background(MaterialTheme.colorScheme.background)) {
        StartupAmbientBackdrop(step = state.navigator.current, hasCustomBackground = look.hasBackground)
        CustomBackground(imageUri = look.backgroundUri, blur = look.backgroundBlur, alpha = look.backgroundAlpha)
    }
}

@Composable
private fun StartupPolicy(state: StartupOnboardingState) {
    val consent = state.consent
    StartupPrivacyPolicyOverlay(
        visible = consent.policyOpen && state.navigator.current == StartupStep.Privacy,
        onClose = consent::closePolicy,
        agreeLabel = startupPrivacyAgreeLabel(consent.accepted, consent.countdown),
        agreeEnabled = consent.canAgree,
        agreeProgress = consent.progress,
        onAgree = {
            // 已同意时按钮显示为下一步, 和底栏一样直接前进; 入口卡片随旧页退场, 不再收回
            if (consent.accepted) consent.leaveEntry()
            state.next()
        },
        collapseToEntry = consent.collapsesToEntry
    )
}
