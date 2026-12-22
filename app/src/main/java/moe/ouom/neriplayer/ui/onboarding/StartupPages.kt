package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSceneLayer
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassNavigationOwner
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassSceneOpacity
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring

/** 页眉、当前这一步和底部操作栏 */
@Composable
internal fun StartupPages(state: StartupOnboardingState, steps: Transition<StartupStep>, glass: StartupGlass) {
    StartupOnboardingLayout(
        header = { StartupPagesHeader(state, steps) },
        actions = { StartupPagesActions(state) }
    ) {
        StartupStepPager(state, steps, glass)
    }
}

@Composable
private fun StartupPagesHeader(state: StartupOnboardingState, steps: Transition<StartupStep>) {
    val navigator = state.navigator
    val twoPane = LocalStartupOnboardingTwoPane.current
    Column(modifier = Modifier.fillMaxWidth()) {
        StartupProgressHeader(
            steps = navigator.steps,
            stepIndex = navigator.index,
            onSkip = if (state.skipTarget != null && !navigator.finishing) state::skip else null
        )
        Column(modifier = Modifier.animateContentSize(spring(0.9f, 420f))) {
            if (navigator.current != StartupStep.Language) Spacer(Modifier.height(2.dp))
            StartupChoiceRail(
                currentStep = navigator.current,
                summaries = startupChoiceSummaries(state),
                onChoiceClick = { choice -> state.goTo(choice.step) }
            )
        }
        if (twoPane) {
            Spacer(Modifier.height(if (LocalStartupOnboardingShortSidebar.current) 16.dp else 28.dp))
            steps.AnimatedContent(
                transitionSpec = {
                    (fadeIn(tween(260, delayMillis = 80)) + slideInVertically(spring(0.86f, 320f)) { it / 6 })
                        .togetherWith(fadeOut(tween(140)) + slideOutVertically(tween(200)) { -it / 10 })
                        .using(SizeTransform(clip = false))
                }
            ) { step ->
                StartupHeroFor(step, state.tabletLandscape, StartupHeroLayout.Pane, this)
            }
        }
    }
}

@Composable
private fun StartupPagesActions(state: StartupOnboardingState) {
    val navigator = state.navigator
    val consent = state.consent
    val step = navigator.current
    StartupMiniPlayerSlot(
        visible = step.showsPlayerPreview && !navigator.finishing,
        anchor = state.preview.anchor
    )
    StartupActionBar(
        showBack = navigator.index > 0,
        backEnabled = navigator.canGoBack,
        onBack = state::back,
        primaryLabel = when (step) {
            StartupStep.Privacy -> startupPrivacyAgreeLabel(consent.accepted, consent.countdown)
            StartupStep.LearningGuide -> stringResource(AppR.string.onboarding_learning_enter_app)
            else -> stringResource(AppR.string.onboarding_action_next)
        },
        primaryEnabled = !navigator.finishing && !consent.waiting && (step != StartupStep.Privacy || consent.canAgree),
        onPrimary = { state.next() },
        primaryProgress = consent.progress.takeIf { step == StartupStep.Privacy }
    )
}

@Composable
private fun StartupStepPager(state: StartupOnboardingState, steps: Transition<StartupStep>, glass: StartupGlass) {
    val clean = NeriDesign.isClean
    val twoPane = LocalStartupOnboardingTwoPane.current
    val viewport = checkNotNull(LocalStartupPageViewport.current)
    steps.AnimatedContent(
        modifier = Modifier.fillMaxSize().onGloballyPositioned { viewport.viewportInRoot = it.boundsInRoot() },
        transitionSpec = { startupStepContentTransform(forward = targetState > initialState, clean = clean) }
    ) { step ->
        // 卡片模糊由宿主统一绘制, 不在页面图层里; 页面和玻璃读同一个透明度才不会一先一后
        val stepAlpha = rememberStartupStepAlpha(clean)
        val parentOpacity = LocalAdvancedGlassSceneOpacity.current
        val opacity = remember(parentOpacity, stepAlpha) { { parentOpacity() * stepAlpha.value } }
        CompositionLocalProvider(
            LocalStartupStepVisibility provides this,
            LocalAdvancedGlassSceneOpacity provides opacity,
            LocalAdvancedGlassNavigationOwner provides step,
            LocalStartupSharedViewport provides viewport.takeUnless { twoPane }
        ) {
            AdvancedGlassSceneLayer(
                controller = glass.controller,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = stepAlpha.value },
                disableStretchOverscroll = state.personalization.hasBackground,
                fixedBackground = true,
                background = { Box(Modifier.fillMaxSize()) }
            ) {
                StartupStepPage(step, state, sceneActive = step == state.navigator.current && !steps.isRunning)
            }
        }
    }
}

/** 单栏时标题跟着内容一起滚动，双栏时标题在左栏 */
@Composable
private fun AnimatedVisibilityScope.StartupStepPage(step: StartupStep, state: StartupOnboardingState, sceneActive: Boolean) {
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .startupEdgeFade(
                topStrength = { scroll.value / 120f },
                bottomStrength = { if (scroll.canScrollForward) 1f else 0f }
            )
            .verticalScroll(scroll)
            // 顶部留白给徽记阴影和描边, 不被滚动容器裁掉
            .padding(top = 10.dp)
    ) {
        if (!LocalStartupOnboardingTwoPane.current) {
            val layout = if (step == StartupStep.Language) StartupHeroLayout.Welcome else StartupHeroLayout.Compact
            StartupHeroFor(step, state.tabletLandscape, layout, this@StartupStepPage)
            Spacer(Modifier.height(24.dp))
        }
        Column(
            modifier = Modifier.animateEnterExit(
                enter = slideInVertically(spring(0.86f, 300f)) { it / 14 },
                exit = ExitTransition.None
            )
        ) {
            StartupStepBody(step, state, sceneActive = sceneActive && !state.navigator.finishing)
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** 页面区域在屏幕上的位置，共享元素飞行时用它裁掉滚出去的部分 */
internal val LocalStartupPageViewport = staticCompositionLocalOf<StartupSharedViewport?> { null }
