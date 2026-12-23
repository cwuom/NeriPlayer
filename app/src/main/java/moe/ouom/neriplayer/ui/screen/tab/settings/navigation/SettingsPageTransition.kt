package moe.ouom.neriplayer.ui.screen.tab.settings.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassNavigationHandoff
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassScene
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassSceneOpacity
import moe.ouom.neriplayer.ui.effect.glass.isolatedAdvancedGlassHorizontalTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import moe.ouom.neriplayer.ui.effect.glass.IOS_PUSH_EASING
import moe.ouom.neriplayer.ui.effect.glass.IOS_PUSH_GESTURE_EASING
import moe.ouom.neriplayer.ui.effect.glass.IOS_PUSH_OPEN_DURATION_MS
import moe.ouom.neriplayer.ui.effect.glass.IOS_PUSH_UNDERLAY_DIM
import moe.ouom.neriplayer.ui.effect.glass.iosPushContentTransform
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.host.rememberHostPredictiveBackTransition
import moe.ouom.neriplayer.ui.screen.tab.settings.page.backTargetPage

internal const val SETTINGS_PAGE_ENTER_DURATION_MS = 300
// 旧页稍慢退场，让新页接上时画面和模糊遮罩保持连续
internal const val SETTINGS_PAGE_EXIT_DURATION_MS = 160
private const val SETTINGS_PAGE_ENTER_SCALE = 0.98f
private const val SETTINGS_PAGE_EXIT_SCALE = 0.99f
private val SettingsPageEnterEasing = CubicBezierEasing(0f, 0f, 0f, 1f)
private val SettingsPageExitEasing = CubicBezierEasing(0.3f, 0f, 1f, 1f)

internal fun settingsPageTransitionSceneTag(page: SettingsPage?): String =
    "settings-transition-scene-${page?.name ?: "home"}"

private fun settingsPageContentTransform(): ContentTransform {
    val enterSpec = tween<Float>(
        durationMillis = SETTINGS_PAGE_ENTER_DURATION_MS,
        easing = SettingsPageEnterEasing
    )
    val exitSpec = tween<Float>(
        durationMillis = SETTINGS_PAGE_EXIT_DURATION_MS,
        easing = SettingsPageExitEasing
    )
    return (fadeIn(enterSpec) + scaleIn(enterSpec, initialScale = SETTINGS_PAGE_ENTER_SCALE))
        .togetherWith(fadeOut(exitSpec) + scaleOut(exitSpec, targetScale = SETTINGS_PAGE_EXIT_SCALE))
}

private fun Modifier.blockInactiveSettingsPage(blocked: Boolean): Modifier = if (blocked) {
    clearAndSetSemantics { hideFromAccessibility() }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    }
} else {
    this
}

@Composable
internal fun SettingsPageTransitionHost(
    activePage: SettingsPage?,
    isolateAdvancedGlassTransitions: Boolean,
    modifier: Modifier = Modifier,
    backEnabled: Boolean = false,
    onBack: () -> Unit = {},
    backTargetOf: (SettingsPage) -> SettingsPage? = SettingsPage::backTargetPage,
    content: @Composable (SettingsPage?) -> Unit
) {
    var displayedPage by remember { mutableStateOf(activePage) }
    var settledPage by remember { mutableStateOf(activePage) }
    val currentActivePage by rememberUpdatedState(activePage)
    // 返回手势按进度拖动缩放淡入的转场；拖到上一级后松手要立刻切换显示页，否则转场会先回弹
    val pageTransition = rememberHostPredictiveBackTransition(
        targetState = displayedPage,
        backEnabled = backEnabled && displayedPage == activePage,
        backTargetState = activePage?.let(backTargetOf),
        onBack = { seekedToBackTarget ->
            val backTarget = currentActivePage?.let(backTargetOf)
            onBack()
            if (seekedToBackTarget) displayedPage = backTarget
        },
        label = "settings_page_switch"
    )
    val transitionIdle = !pageTransition.isRunning &&
        pageTransition.currentState == pageTransition.targetState
    // 连点时只保留最新请求，先完成当前交接，避免中断后旧场景被提前移除
    if (transitionIdle && settledPage == pageTransition.currentState && displayedPage != activePage) {
        displayedPage = activePage
    }
    pageTransition.AnimatedContent(
        modifier = modifier.fillMaxSize().clipToBounds(),
        contentAlignment = Alignment.Center,
        transitionSpec = { settingsPageContentTransform().using(SizeTransform(clip = true)) }
    ) { page ->
        val sceneAlpha = transition.animateFloat(
            transitionSpec = {
                if (targetState == EnterExitState.Visible) {
                    tween(
                        durationMillis = SETTINGS_PAGE_ENTER_DURATION_MS,
                        easing = SettingsPageEnterEasing
                    )
                } else {
                    tween(durationMillis = SETTINGS_PAGE_EXIT_DURATION_MS, easing = SettingsPageExitEasing)
                }
            },
            label = "settings_glass_opacity"
        ) { state -> if (state == EnterExitState.Visible) 1f else 0f }
        val blocked by remember(page, activePage, displayedPage, sceneAlpha) {
            derivedStateOf { page != activePage || page != displayedPage || sceneAlpha.value <= 0f }
        }
        val parentGlassOpacity = LocalAdvancedGlassSceneOpacity.current
        val glassOpacity = remember(parentGlassOpacity, sceneAlpha) {
            { parentGlassOpacity() * sceneAlpha.value }
        }
        Box(Modifier.fillMaxSize().testTag(settingsPageTransitionSceneTag(page))) {
            Box(Modifier.fillMaxSize().blockInactiveSettingsPage(blocked)) {
                AdvancedGlassNavigationHandoff(
                    enabled = shouldHandoffGlass(isolateAdvancedGlassTransitions, transition.isRunning)
                ) {
                    AdvancedGlassScene(
                        active = shouldShowActiveGlassScene(isolateAdvancedGlassTransitions, page, activePage)
                    ) {
                        CompositionLocalProvider(LocalAdvancedGlassSceneOpacity provides glassOpacity) {
                            content(page)
                        }
                    }
                }
            }
        }
    }
    // 完成动画后先提交旧场景清理，避免切回上一页时复用尚未退出的场景
    SideEffect {
        if (transitionIdle) {
            settledPage = pageTransition.currentState
        }
    }
}

@Composable
internal fun PhoneSettingsPageTransitionHost(
    activePage: SettingsPage?,
    isolateAdvancedGlassTransitions: Boolean,
    backEnabled: Boolean,
    onBack: () -> Unit,
    backTargetOf: (SettingsPage) -> SettingsPage? = SettingsPage::backTargetPage,
    content: @Composable (SettingsPage?) -> Unit
) {
    // 自定义背景图要透出来，不能给页面垫纯色底，此时保留整页横移
    val iosPush = NeriDesign.tokens.enhancedEffects && !LocalHasCustomBackground.current
    // 返回手势按进度拖动同一个横向转场，松手后返回上一级，取消时回弹
    val pageTransition = rememberHostPredictiveBackTransition(
        targetState = activePage,
        backEnabled = backEnabled,
        backTargetState = activePage?.let(backTargetOf),
        onBack = { onBack() },
        label = "settings_page_switch",
        previewEasing = if (iosPush) IOS_PUSH_GESTURE_EASING else LinearEasing
    )
    val zOrder = remember { SettingsPageZOrder() }
    pageTransition.AnimatedContent(
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            val forward = isForwardSettingsPageTransition(initialState, targetState, backTargetOf)
            val transform = if (iosPush) {
                iosPushContentTransform(forward, zOrder.targetZIndex(initialState, targetState, forward))
            } else {
                isolatedAdvancedGlassHorizontalTransition(forward)
            }
            transform.using(SizeTransform(clip = true))
        }
    ) { page ->
        val underlayDim = if (iosPush) {
            val forward = isForwardSettingsPageTransition(
                pageTransition.segment.initialState,
                pageTransition.segment.targetState,
                backTargetOf
            )
            transition.animateFloat(
                transitionSpec = { tween(IOS_PUSH_OPEN_DURATION_MS, easing = IOS_PUSH_EASING) },
                label = "settings_page_underlay_dim"
            ) { state -> resolveIosPushUnderlayDim(state, forward) }
        } else {
            null
        }
        val pageBackground = MaterialTheme.colorScheme.background
        Box(
            Modifier
                .fillMaxSize()
                .testTag(settingsPageTransitionSceneTag(page))
                .then(if (iosPush) Modifier.background(pageBackground) else Modifier)
                .drawWithContent {
                    drawContent()
                    val dim = underlayDim?.value ?: 0f
                    if (dim > 0.001f) drawRect(Color.Black, alpha = dim)
                }
        ) {
            AdvancedGlassNavigationHandoff(
                enabled = shouldHandoffGlass(isolateAdvancedGlassTransitions, transition.isRunning)
            ) {
                AdvancedGlassScene(
                    active = shouldShowActiveGlassScene(isolateAdvancedGlassTransitions, page, activePage)
                ) {
                    content(page)
                }
            }
        }
    }
}

/**
 * AnimatedContent 只在页面进场时读一次 zIndex。从子页返回时父页会以返回方向重新进场，
 * 若按方向固定取 ±1，它再返回上一级时会和上一级同层，上一级被画到它上面。
 * 这里和 Navigation Compose 一样相对离开的页面加减一层
 */
internal class SettingsPageZOrder {
    private val zIndices = HashMap<SettingsPage?, Float>()

    fun targetZIndex(initial: SettingsPage?, target: SettingsPage?, forward: Boolean): Float {
        val initialZIndex = zIndices.getOrPut(initial) { 0f }
        if (target == initial) return initialZIndex
        return (if (forward) initialZIndex + 1f else initialZIndex - 1f).also { zIndices[target] = it }
    }
}

/** 推入时被盖住的是旧页，返回时露出来的是新页，只有这一页随转场压暗 */
internal fun resolveIosPushUnderlayDim(state: EnterExitState, forward: Boolean): Float {
    val underlay = if (forward) state == EnterExitState.PostExit else state == EnterExitState.PreEnter
    return if (underlay) IOS_PUSH_UNDERLAY_DIM else 0f
}
