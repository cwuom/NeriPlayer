package moe.ouom.neriplayer.ui.navigation

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.IntState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.component.focus.rememberPageInputMode
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassNavigationHandoff
import moe.ouom.neriplayer.ui.effect.glass.ADVANCED_GLASS_MAIN_TAB_TRANSITION_DURATION_MS
import moe.ouom.neriplayer.ui.effect.glass.DRAWER_NAVIGATION_CLOSE_DURATION_MS
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassNavigationOwner
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassSceneOpacity
import moe.ouom.neriplayer.ui.effect.glass.advancedGlassMainTabTransitionSpec
import moe.ouom.neriplayer.util.platform.PHONE_SMALLEST_SCREEN_WIDTH_DP
import kotlin.math.abs
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.navigation.miniplayer.suppressInactiveMiniPlayerScroll
import moe.ouom.neriplayer.ui.theme.HeldPalette
import moe.ouom.neriplayer.ui.theme.NeriDesign

@Immutable
internal data class MainTabGlassOwner(
    val route: String
)

internal enum class MainTabLayerScenePhase {
    Settled,
    Exiting,
    Entering
}

@Immutable
internal data class MainTabLayerScene(
    val route: String,
    val phase: MainTabLayerScenePhase,
    val direction: Int = 0,
    val transitionToken: Long = 0L,
    val glassOwner: MainTabGlassOwner = MainTabGlassOwner(route)
)

internal fun resolveMainTabLayerSceneOffsetFraction(
    phase: MainTabLayerScenePhase,
    direction: Int,
    progress: Float
): Float {
    val clampedProgress = progress.coerceIn(0f, 1f)
    return when (phase) {
        MainTabLayerScenePhase.Settled -> 0f
        MainTabLayerScenePhase.Exiting -> -direction * clampedProgress
        MainTabLayerScenePhase.Entering -> direction * (1f - clampedProgress)
    }
}

private const val MAIN_TAB_HIDDEN_SCALE = 0.94f
private const val DARK_SURFACE_LUMINANCE = 0.5f

internal fun shouldUseMainTabScaleTransition(smallestScreenWidthDp: Int): Boolean =
    smallestScreenWidthDp >= PHONE_SMALLEST_SCREEN_WIDTH_DP

@Immutable
internal data class MainTabLayerSceneTransform(
    val scale: Float,
    val alpha: Float
)

internal fun resolveMainTabLayerSceneTransform(offsetFraction: Float): MainTabLayerSceneTransform {
    val alpha = 1f - abs(offsetFraction).coerceIn(0f, 1f)
    return MainTabLayerSceneTransform(
        scale = MAIN_TAB_HIDDEN_SCALE + (1f - MAIN_TAB_HIDDEN_SCALE) * alpha,
        alpha = alpha
    )
}

internal fun shouldBlockMainTabSceneInput(phase: MainTabLayerScenePhase, offsetFraction: Float): Boolean =
    phase == MainTabLayerScenePhase.Exiting || abs(offsetFraction) >= 1f

private fun Modifier.blockInactiveMainTabScene(blocked: Boolean): Modifier = if (blocked) {
    // 准备中和退场场景不能响应触摸或无障碍操作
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

/** 只让读取它的宿主重组；换成静态值会在切换中途把整页重算一遍 */
internal val LocalMainTabSceneRestored = compositionLocalOf { false }

internal fun shouldSuppressRestoredMainTabHostEntry(
    restoredEntry: Boolean,
    initialDepth: Int,
    targetDepth: Int
): Boolean = restoredEntry && targetDepth > initialDepth

internal fun resolveMainTabDetailInitialVisibility(
    restoredDetailVisibility: Boolean,
    initiallyVisible: Boolean
): Boolean = restoredDetailVisibility || initiallyVisible

@Composable
internal fun rememberMainTabSceneRestoredEntry(): Boolean =
    LocalMainTabSceneRestored.current

@Composable
internal fun rememberMainTabDetailVisibilityState(
    detailKey: Any?,
    initiallyVisible: Boolean = false
): MutableTransitionState<Boolean> {
    val restoredDetailVisibility = key(detailKey) {
        var wasVisibleBeforeTabSwitch by rememberSaveable { mutableStateOf(false) }
        val startsVisible = resolveMainTabDetailInitialVisibility(
            restoredDetailVisibility = wasVisibleBeforeTabSwitch,
            initiallyVisible = initiallyVisible
        )
        SideEffect {
            wasVisibleBeforeTabSwitch = true
        }
        startsVisible
    }
    return remember(detailKey, initiallyVisible) {
        MutableTransitionState(
            restoredDetailVisibility
        ).apply {
            targetState = true
        }
    }
}

@Composable
internal fun <S> Transition<S>.animateMainTabDetailCloseRootRevealFraction(
    navigationDepth: (S) -> Int,
    label: String
): Float {
    val revealFraction by animateFloat(
        transitionSpec = {
            tween(
                durationMillis = DRAWER_NAVIGATION_CLOSE_DURATION_MS,
                easing = FastOutSlowInEasing
            )
        },
        label = "${label}_root_reveal"
    ) { state ->
        if (navigationDepth(state) == 0) 1f else 0f
    }
    val closingToRoot = navigationDepth(currentState) > 0 &&
        navigationDepth(targetState) == 0
    return if (closingToRoot) revealFraction else 1f
}

internal fun Modifier.clipMainTabDetailCloseRoot(
    revealFraction: Float
): Modifier = drawWithContent {
    val revealBottom = size.height * revealFraction.coerceIn(0f, 1f)
    clipRect(bottom = revealBottom) {
        this@drawWithContent.drawContent()
    }
}

@Composable
internal fun rememberMainTabLayerTransitionState(
    initialRoute: String
): MainTabLayerTransitionState {
    val scope = rememberCoroutineScope()
    val transitionState = remember(scope) {
        MainTabLayerTransitionState(
            controller = MainTabLayerTransitionController(scope, initialRoute)
        )
    }
    DisposableEffect(transitionState) {
        onDispose(transitionState::dispose)
    }
    return transitionState
}

@Stable
internal class MainTabLayerTransitionState internal constructor(
    private val controller: MainTabLayerTransitionController
) {
    val visibleScenes: List<MainTabLayerScene>
        get() = controller.visibleScenes

    val visibleRoutes: List<String> by derivedStateOf(structuralEqualityPolicy()) {
        controller.visibleScenes.map(MainTabLayerScene::route)
    }

    val visibleGlassOwners: Set<MainTabGlassOwner> by derivedStateOf(structuralEqualityPolicy()) {
        visibleRoutes.mapTo(linkedSetOf(), ::MainTabGlassOwner)
    }

    val switching: Boolean get() = visibleRoutes.size > 1

    fun request(targetRoute: String) = controller.request(targetRoute)

    fun beginPredictiveBack(targetRoute: String): Boolean = controller.beginPredictiveBack(targetRoute)

    fun seekPredictiveBack(progress: Float) = controller.seekPredictiveBack(progress)

    fun cancelPredictiveBack() = controller.cancelPredictiveBack()

    fun commitPredictiveBack() = controller.commitPredictiveBack()

    /** 看不见的页面按完全移出计算 */
    fun offsetFractionFor(route: String): Float =
        sceneFor(route)?.let(controller::offsetFractionFor) ?: 1f

    fun sceneFor(route: String): MainTabLayerScene? =
        controller.visibleScenes.firstOrNull { it.route == route }

    fun onContainerWidthChanged(widthPx: Int) {
        controller.onContainerWidthChanged(widthPx)
    }

    fun onInitialSceneFrameRendered() {
        controller.onInitialSceneFrameRendered()
    }

    fun onIncomingScenePrepared(transitionToken: Long) {
        controller.onIncomingScenePrepared(transitionToken)
    }

    fun dispose() {
        controller.dispose()
    }
}

@Composable
internal fun MainTabLayerHost(
    selectedRoute: String,
    modifier: Modifier = Modifier,
    content: @Composable (route: String) -> Unit
) {
    val transitionState = rememberMainTabLayerTransitionState(selectedRoute)
    MainTabLayerHost(
        selectedRoute = selectedRoute,
        transitionState = transitionState,
        modifier = modifier,
        content = content
    )
}

/**
 * 主标签页的叠放层。每一页是独立的子组合：切换时只有位移、缩放和透明度在变，页面本身不重组
 */
@Composable
internal fun MainTabLayerHost(
    selectedRoute: String,
    transitionState: MainTabLayerTransitionState,
    modifier: Modifier = Modifier,
    backHandlingEnabled: Boolean = true,
    retention: MainTabRetention = MainTabRetention(),
    isQuiet: () -> Boolean = { true },
    content: @Composable (route: String) -> Unit
) {
    LaunchedEffect(transitionState, selectedRoute) {
        transitionState.request(selectedRoute)
    }
    LaunchedEffect(transitionState) {
        withFrameNanos { }
        withFrameNanos { }
        transitionState.onInitialSceneFrameRendered()
    }
    val widthPx = remember { mutableIntStateOf(0) }
    val latestContent by rememberUpdatedState(content)
    val backRoute = rememberUpdatedState(selectedRoute.takeIf { backHandlingEnabled })
    val stateHolder = rememberSaveableStateHolder()
    val pool = remember(transitionState, stateHolder) {
        MainTabPagePool { page ->
            MainTabPageLayer(page, transitionState, widthPx) {
                MainTabSceneBackScope(enabled = { backRoute.value == page.route }) {
                    stateHolder.SaveableStateProvider(page.route) {
                        latestContent(page.route)
                    }
                    MainTabPageEffects(page, transitionState)
                }
            }
        }
    }
    pool.onAppearance(rememberMainTabAppearance()) { transitionState.visibleRoutes }
    MainTabSwitchHandoff(transitionState) {
        SubcomposeLayout(
            state = pool.slots,
            modifier = modifier
                .clipToBounds()
                .onSizeChanged { size ->
                    widthPx.intValue = size.width
                    transitionState.onContainerWidthChanged(size.width)
                }
        ) { constraints ->
            val visibleRoutes = transitionState.visibleRoutes
            val shown = arrayOfNulls<List<Placeable>>(visibleRoutes.size)
            pool.pagesFor(visibleRoutes, retention.keepsHiddenPages, constraints).forEach { page ->
                val measurables = subcompose(page.route, page.slot)
                val order = visibleRoutes.indexOf(page.route)
                if (order >= 0) shown[order] = measurables.map { it.measure(constraints) }
            }
            val pages = shown.filterNotNull().flatten()
            layout(
                width = constraints.constrainWidth(pages.maxOfOrNull(Placeable::width) ?: 0),
                height = constraints.constrainHeight(pages.maxOfOrNull(Placeable::height) ?: 0)
            ) {
                // 进入的页面始终盖在离开的页面上面，与它们的创建先后无关
                shown.forEachIndexed { order, placeables ->
                    placeables?.forEach { it.place(0, 0, zIndex = order.toFloat()) }
                }
            }
        }
    }
    MainTabMemoryPressureEffect(pool) { transitionState.visibleRoutes }
    MainTabPrewarmEffect(pool, retention) { !transitionState.switching && isQuiet() }
}

/**
 * 这些值一变，每个标签页都要整体重算。只换颜色不算在内：藏着的页面由 [HeldPalette] 停在旧配色，
 * 不然每切一首歌都要把它们拆掉重搭；明暗切换会连带图片和状态栏一起变，仍然重搭
 */
@Composable
private fun rememberMainTabAppearance(): Any =
    listOf(
        MaterialTheme.colorScheme.surface.luminance() < DARK_SURFACE_LUMINANCE,
        NeriDesign.tokens,
        LocalConfiguration.current,
        LocalDensity.current,
        LocalLayoutDirection.current
    )

@Composable
private fun MainTabSwitchHandoff(
    transitionState: MainTabLayerTransitionState,
    content: @Composable () -> Unit
) {
    AdvancedGlassNavigationHandoff(enabled = transitionState.switching, content = content)
}

/** 承载一页的位移和透明度，并向页面内提供玻璃归属、生命周期和是否可见 */
@Composable
private fun MainTabPageLayer(
    page: MainTabPage,
    transitionState: MainTabLayerTransitionState,
    widthPx: IntState,
    content: @Composable () -> Unit
) {
    val useScaleTransition = shouldUseMainTabScaleTransition(
        LocalConfiguration.current.smallestScreenWidthDp
    )
    val parentGlassOpacity = LocalAdvancedGlassSceneOpacity.current
    val glassOpacity = remember(page, transitionState, parentGlassOpacity, useScaleTransition) {
        {
            parentGlassOpacity() * mainTabSceneAlpha(
                transitionState.offsetFractionFor(page.route),
                useScaleTransition
            )
        }
    }
    val onScreen by remember(page, transitionState) {
        derivedStateOf(structuralEqualityPolicy()) { page.route in transitionState.visibleRoutes }
    }
    val blockSceneInput by remember(page, transitionState) {
        derivedStateOf(structuralEqualityPolicy()) {
            shouldBlockMainTabSceneInput(
                transitionState.sceneFor(page.route)?.phase ?: MainTabLayerScenePhase.Exiting,
                transitionState.offsetFractionFor(page.route)
            )
        }
    }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(page, onScreen) {
        // 页面不再销毁，输入框的焦点要主动交还，键盘才会收起
        if (!onScreen && page.hasFocus) focusManager.clearFocus(force = true)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .mainTabSceneOffset(useScaleTransition) {
                (transitionState.offsetFractionFor(page.route) * widthPx.intValue).roundToInt()
            }
            .blockInactiveMainTabScene(blockSceneInput)
            .suppressInactiveMiniPlayerScroll(blockSceneInput)
            .onFocusChanged { page.hasFocus = it.hasFocus }
            .graphicsLayer {
                if (useScaleTransition) {
                    val transform = resolveMainTabLayerSceneTransform(
                        transitionState.offsetFractionFor(page.route)
                    )
                    scaleX = transform.scale
                    scaleY = transform.scale
                    alpha = transform.alpha
                }
                transformOrigin = TransformOrigin.Center
            }
    ) {
        CompositionLocalProvider(
            LocalAdvancedGlassSceneOpacity provides glassOpacity,
            LocalAdvancedGlassNavigationOwner provides page.glassOwner,
            LocalMainTabSceneRestored provides page.restored,
            LocalPageOnScreen provides onScreen,
            LocalInputModeManager provides rememberPageInputMode { !onScreen },
            // 隐藏页面仍收数据，切回来就是最新的；只有正在显示的页面才算在前台
            LocalLifecycleOwner provides rememberLifecycleOwner(
                maxLifecycle = if (onScreen) Lifecycle.State.RESUMED else Lifecycle.State.STARTED
            )
        ) {
            HeldPalette(visible = onScreen, content = content)
        }
    }
}

private fun mainTabSceneAlpha(offsetFraction: Float, useScaleTransition: Boolean): Float =
    if (useScaleTransition) resolveMainTabLayerSceneTransform(offsetFraction).alpha else 1f

private fun Modifier.mainTabSceneOffset(useScaleTransition: Boolean, x: () -> Int): Modifier =
    if (useScaleTransition) this else offset { IntOffset(x = x(), y = 0) }

/** 首帧过后撤销恢复标记，并在首次切换前确认新页面已经画出来 */
@Composable
private fun MainTabPageEffects(page: MainTabPage, transitionState: MainTabLayerTransitionState) {
    LaunchedEffect(page) {
        withFrameNanos { }
        page.consumeRestored()
    }
    val preparationToken by remember(page, transitionState) {
        derivedStateOf(structuralEqualityPolicy()) {
            transitionState.sceneFor(page.route)?.transitionToken ?: 0L
        }
    }
    LaunchedEffect(preparationToken) {
        if (preparationToken == 0L) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        transitionState.onIncomingScenePrepared(preparationToken)
    }
}

@Composable
private fun MainTabSceneBackScope(
    enabled: () -> Boolean,
    content: @Composable () -> Unit
) {
    val navigationOwner = LocalNavigationEventDispatcherOwner.current
    if (navigationOwner != null) {
        val sceneOwner = rememberNavigationEventDispatcherOwner(
            enabled = enabled(),
            parent = navigationOwner
        )
        CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides sceneOwner, content = content)
    } else {
        val parentOwner = LocalOnBackPressedDispatcherOwner.current
        val ownsBack = enabled()
        val sceneOwner = remember(parentOwner, ownsBack) {
            if (ownsBack) parentOwner else parentOwner?.let { parent ->
                object : OnBackPressedDispatcherOwner {
                    override val lifecycle = parent.lifecycle
                    override val onBackPressedDispatcher = OnBackPressedDispatcher()
                }
            }
        }
        if (sceneOwner == null) {
            content()
        } else {
            CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides sceneOwner, content = content)
        }
    }
}

@Stable
internal class MainTabLayerTransitionController(
    private val scope: CoroutineScope,
    initialRoute: String
) {
    private var fromRouteState by mutableStateOf<String?>(null)
    private var toRouteState by mutableStateOf(initialRoute)
    private var directionState by mutableIntStateOf(1)
    private var progressState by mutableFloatStateOf(1f)
    private var runningState by mutableStateOf(false)
    private var transitionJob: Job? = null
    private var generation = 0L
    private var containerReady = false
    private var containerHasWidth = false
    private var initialSceneFrameRendered = false
    private var pendingTransitionStart: TransitionStart? = null
    private var awaitingIncomingScenePreparation = false
    private var hasStartedTabAnimation = false
    private var queuedTargetRoute: String? = null
    private var predictiveBackActive = false
    private var predictiveBackStartProgress = 0f

    val visibleScenes: List<MainTabLayerScene>
        get() {
            val fromRoute = fromRouteState
            if (!runningState || fromRoute == null || fromRoute == toRouteState) {
                return listOf(
                    MainTabLayerScene(
                        route = toRouteState,
                        phase = MainTabLayerScenePhase.Settled
                    )
                )
            }
            return listOf(
                MainTabLayerScene(
                    route = fromRoute,
                    phase = MainTabLayerScenePhase.Exiting,
                    direction = directionState
                ),
                MainTabLayerScene(
                    route = toRouteState,
                    phase = MainTabLayerScenePhase.Entering,
                    direction = directionState,
                    transitionToken = if (awaitingIncomingScenePreparation) {
                        generation
                    } else {
                        0L
                    }
                )
            )
        }

    fun offsetFractionFor(scene: MainTabLayerScene): Float =
        resolveMainTabLayerSceneOffsetFraction(
            phase = scene.phase,
            direction = scene.direction,
            progress = progressState
        )

    fun beginPredictiveBack(targetRoute: String): Boolean {
        if (!containerReady || predictiveBackActive) return false
        val next = resolveNextTransition(targetRoute) ?: return false
        generation++
        transitionJob?.cancel()
        transitionJob = null
        fromRouteState = next.fromRoute
        toRouteState = next.toRoute
        directionState = next.direction
        progressState = next.progress.coerceIn(0f, 1f)
        predictiveBackStartProgress = progressState
        awaitingIncomingScenePreparation = false
        runningState = true
        predictiveBackActive = true
        return true
    }

    fun seekPredictiveBack(progress: Float) {
        if (!predictiveBackActive || !progress.isFinite()) return
        progressState = predictiveBackStartProgress +
            (1f - predictiveBackStartProgress) * progress.coerceIn(0f, 1f)
    }

    fun cancelPredictiveBack() = settlePredictiveBack(commit = false)

    fun commitPredictiveBack() = settlePredictiveBack(commit = true)

    private fun settlePredictiveBack(commit: Boolean) {
        if (!predictiveBackActive) return
        predictiveBackActive = false
        // 取消后仍需完成手势开始前已选中的页面，提交返回时才放弃它
        if (commit) queuedTargetRoute = null
        hasStartedTabAnimation = true
        val requestGeneration = generation
        val targetProgress = if (commit) 1f else 0f
        val durationMillis = (
            ADVANCED_GLASS_MAIN_TAB_TRANSITION_DURATION_MS * abs(targetProgress - progressState)
        ).roundToInt().coerceAtLeast(1)
        transitionJob = scope.launch {
            try {
                animateProgressTo(
                    targetValue = targetProgress,
                    requestGeneration = requestGeneration,
                    animationSpec = advancedGlassMainTabTransitionSpec(durationMillis)
                )
            } finally {
                if (requestGeneration == generation) {
                    if (!commit) {
                        toRouteState = fromRouteState ?: toRouteState
                    }
                    settleAtTarget()
                }
            }
        }
    }

    fun request(targetRoute: String) {
        if (predictiveBackActive) {
            if (targetRoute == fromRouteState) {
                queuedTargetRoute = null
                cancelPredictiveBack()
                return
            }
            commitPredictiveBack()
        }
        if (!containerReady) {
            if (pendingTransitionStart?.toRoute == targetRoute) return
            if (targetRoute == toRouteState) {
                pendingTransitionStart = null
                return
            }
            pendingTransitionStart = resolveNextTransition(targetRoute)
            return
        }
        if (runningState) {
            if (
                awaitingIncomingScenePreparation &&
                progressState == 0f &&
                targetRoute == fromRouteState
            ) {
                cancelIncomingScenePreparation()
                return
            }
            if (targetRoute == toRouteState) {
                queuedTargetRoute = null
                return
            }
            if (awaitingIncomingScenePreparation && progressState == 0f) {
                val next = resolveNextTransition(targetRoute) ?: return
                startTransition(next)
            } else {
                queuedTargetRoute = targetRoute
            }
            return
        }
        if (targetRoute == toRouteState && (!runningState || fromRouteState == null)) return
        val next = resolveNextTransition(targetRoute) ?: return
        startTransition(next)
    }

    fun onContainerWidthChanged(widthPx: Int) {
        if (widthPx <= 0) return
        containerHasWidth = true
        startPendingTransitionIfReady()
    }

    fun onInitialSceneFrameRendered() {
        initialSceneFrameRendered = true
        startPendingTransitionIfReady()
    }

    fun onIncomingScenePrepared(transitionToken: Long) {
        if (
            !runningState ||
            !awaitingIncomingScenePreparation ||
            transitionToken != generation
        ) {
            return
        }
        awaitingIncomingScenePreparation = false
        launchTransition(transitionToken)
    }

    private fun launchTransition(requestGeneration: Long) {
        hasStartedTabAnimation = true
        transitionJob = scope.launch {
            try {
                animateProgressTo(targetValue = 1f, requestGeneration = requestGeneration)
            } finally {
                if (requestGeneration == generation) {
                    settleAtTarget()
                }
            }
        }
    }

    private fun startPendingTransitionIfReady() {
        if (containerReady || !containerHasWidth || !initialSceneFrameRendered) return
        containerReady = true
        val pendingTransition = pendingTransitionStart ?: return
        pendingTransitionStart = null
        startTransition(pendingTransition)
    }

    private fun startTransition(next: TransitionStart) {
        val requestGeneration = ++generation
        transitionJob?.cancel()
        fromRouteState = next.fromRoute
        toRouteState = next.toRoute
        directionState = next.direction
        progressState = next.progress.coerceIn(0f, 1f)
        awaitingIncomingScenePreparation = !hasStartedTabAnimation
        runningState = true
        transitionJob = null
        if (!awaitingIncomingScenePreparation) {
            launchTransition(requestGeneration)
        }
    }

    private fun cancelIncomingScenePreparation() {
        val currentFromRoute = fromRouteState ?: return
        generation++
        transitionJob?.cancel()
        transitionJob = null
        fromRouteState = null
        toRouteState = currentFromRoute
        progressState = 1f
        runningState = false
        awaitingIncomingScenePreparation = false
        queuedTargetRoute = null
    }

    fun dispose() {
        generation++
        transitionJob?.cancel()
        transitionJob = null
        predictiveBackActive = false
        runningState = false
        fromRouteState = null
        pendingTransitionStart = null
        containerReady = false
        containerHasWidth = false
        initialSceneFrameRendered = false
        awaitingIncomingScenePreparation = false
        hasStartedTabAnimation = false
        queuedTargetRoute = null
    }

    private fun resolveNextTransition(targetRoute: String): TransitionStart? {
        val currentFromRoute = fromRouteState
        val currentToRoute = toRouteState
        if (!runningState || currentFromRoute == null || currentFromRoute == currentToRoute) {
            val direction = resolveMainTabTransitionDirection(currentToRoute, targetRoute)
                ?: return null
            return TransitionStart(
                fromRoute = currentToRoute,
                toRoute = targetRoute,
                direction = direction,
                progress = 0f
            )
        }
        if (targetRoute == currentToRoute) return null
        if (targetRoute == currentFromRoute) {
            return TransitionStart(
                fromRoute = currentToRoute,
                toRoute = currentFromRoute,
                direction = -directionState,
                progress = 1f - progressState
            )
        }

        val direction = directionState.toFloat()
        val candidates = listOf(
            RouteOffset(
                route = currentFromRoute,
                offsetFraction = -direction * progressState
            ),
            RouteOffset(
                route = currentToRoute,
                offsetFraction = direction * (1f - progressState)
            )
        )
        return candidates.mapNotNull { candidate ->
            val nextDirection = resolveMainTabTransitionDirection(
                initialRoute = candidate.route,
                targetRoute = targetRoute
            ) ?: return@mapNotNull null
            val nextProgress = (
                -candidate.offsetFraction / nextDirection.toFloat()
            ).coerceIn(0f, 1f)
            val projectedOffset = -nextDirection * nextProgress
            TransitionCandidate(
                start = TransitionStart(
                    fromRoute = candidate.route,
                    toRoute = targetRoute,
                    direction = nextDirection,
                    progress = nextProgress
                ),
                snapDistance = abs(projectedOffset - candidate.offsetFraction),
                centerDistance = abs(candidate.offsetFraction)
            )
        }.minWithOrNull(
            compareBy<TransitionCandidate> { it.snapDistance }
                .thenBy { it.centerDistance }
        )?.start
    }

    private suspend fun animateProgressTo(
        targetValue: Float,
        requestGeneration: Long,
        animationSpec: FiniteAnimationSpec<Float> = mainTabAnimationSpec()
    ) {
        animate(
            initialValue = progressState,
            targetValue = targetValue,
            animationSpec = animationSpec
        ) { value, _ ->
            if (requestGeneration == generation) {
                progressState = value
            }
        }
    }

    private fun mainTabAnimationSpec(): FiniteAnimationSpec<Float> =
        advancedGlassMainTabTransitionSpec(
            ADVANCED_GLASS_MAIN_TAB_TRANSITION_DURATION_MS
        )

    private fun settleAtTarget() {
        progressState = 1f
        fromRouteState = null
        runningState = false
        transitionJob = null
        awaitingIncomingScenePreparation = false
        val queuedRoute = queuedTargetRoute ?: return
        queuedTargetRoute = null
        if (queuedRoute == toRouteState) return
        startTransition(resolveNextTransition(queuedRoute) ?: return)
    }

    private data class TransitionStart(
        val fromRoute: String,
        val toRoute: String,
        val direction: Int,
        val progress: Float
    )

    private data class RouteOffset(
        val route: String,
        val offsetFraction: Float
    )

    private data class TransitionCandidate(
        val start: TransitionStart,
        val snapDistance: Float,
        val centerDistance: Float
    )
}
