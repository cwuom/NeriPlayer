package moe.ouom.neriplayer.ui.navigation.miniplayer

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import kotlin.math.abs

internal val MINI_PLAYER_SCROLL_COLLAPSE_THRESHOLD = 28.dp
internal val MINI_PLAYER_SCROLL_EXPAND_THRESHOLD = 16.dp
internal const val MINI_PLAYER_SCROLL_MIN_DELTA_PX = 0.5f
internal const val MINI_PLAYER_SCROLL_STOW_DURATION_MS = 280
internal const val MINI_PLAYER_SCROLL_REVEAL_DURATION_MS = 280
private const val MINI_PLAYER_SCROLL_STOW_SCALE = 0.90f
private val MiniPlayerScrollStowPivot = TransformOrigin(0.5f, 1f)

/** 向下滚动收起时的收纳动画：向底边折收裁剪并伴随轻微向内缩放与尾段淡出 */
internal fun miniPlayerScrollStowExitTransition(): ExitTransition =
    shrinkVertically(
        animationSpec = tween(
            durationMillis = MINI_PLAYER_SCROLL_STOW_DURATION_MS,
            easing = FastOutSlowInEasing
        ),
        shrinkTowards = Alignment.Top,
        clip = true
    ) + scaleOut(
        animationSpec = tween(
            durationMillis = MINI_PLAYER_SCROLL_STOW_DURATION_MS,
            easing = FastOutSlowInEasing
        ),
        targetScale = MINI_PLAYER_SCROLL_STOW_SCALE,
        transformOrigin = MiniPlayerScrollStowPivot
    ) + fadeOut(
        animationSpec = tween(
            durationMillis = 180,
            delayMillis = 90,
            easing = FastOutSlowInEasing
        )
    )

/** 向上滚动或切页恢复时的弹出动画：从底边展开抬升并由收纳态舒展回原尺寸 */
internal fun miniPlayerScrollRevealEnterTransition(): EnterTransition =
    expandVertically(
        animationSpec = tween(
            durationMillis = MINI_PLAYER_SCROLL_REVEAL_DURATION_MS,
            easing = FastOutSlowInEasing
        ),
        expandFrom = Alignment.Top,
        clip = true
    ) + scaleIn(
        animationSpec = tween(
            durationMillis = MINI_PLAYER_SCROLL_REVEAL_DURATION_MS,
            easing = FastOutSlowInEasing
        ),
        initialScale = MINI_PLAYER_SCROLL_STOW_SCALE,
        transformOrigin = MiniPlayerScrollStowPivot
    ) + fadeIn(
        animationSpec = tween(
            durationMillis = 180,
            easing = FastOutSlowInEasing
        )
    )

/**
 * 页面内程序化回顶（如点标题栏空白）或宿主内切页时调用，同步恢复因滚动收起的底部播放卡片。
 * 开关关闭时为 null；用动态的 Local，开关变化只重组读取它的地方，不必重算整页
 */
internal val LocalMiniPlayerScrollReveal = compositionLocalOf<(() -> Unit)?> { null }

/** 供非活跃/退场中的导航场景同步标记屏蔽当次 nestedScroll 回调，避免旧页面惯性滑动再次收起卡片 */
internal val LocalMiniPlayerScrollSceneSuppressor = compositionLocalOf<(() -> Unit)?> { null }

/** 页面自己滚到某个位置（如从设置搜索跳到某一行）时，前后各调用一次，期间的滚动不算用户在往下翻 */
internal val LocalMiniPlayerScrollHold = compositionLocalOf<((Boolean) -> Unit)?> { null }

@Composable
internal fun Modifier.suppressInactiveMiniPlayerScroll(blocked: Boolean): Modifier {
    val onSuppress = LocalMiniPlayerScrollSceneSuppressor.current ?: return this
    val latestBlocked by rememberUpdatedState(blocked)
    val latestOnSuppress by rememberUpdatedState(onSuppress)
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (latestBlocked) {
                    latestOnSuppress()
                }
                return Offset.Zero
            }
        }
    }
    return nestedScroll(connection)
}

/**
 * 监听页面滚动。空列表、出错提示这类没有滚动内容的页面不产生嵌套滚动，
 * 卡片收起后在那里向下拖动也要能找回它
 */
internal fun Modifier.miniPlayerScrollSource(state: MiniPlayerScrollVisibilityState): Modifier =
    nestedScroll(state.nestedScrollConnection).pointerInput(state) {
        snapshotFlow { state.collapsed }.collectLatest { collapsed ->
            if (collapsed) detectVerticalDragGestures { _, deltaY -> state.onUnhandledDrag(deltaY) }
        }
    }

internal data class MiniPlayerScrollStepResult(
    val collapsed: Boolean,
    val accumulatedDeltaPx: Float
)

/**
 * 从一次 nestedScroll 后置回调中提取有效的纵向滚动量：
 * - 常规情况只消费页面真实滚动量（`consumed.y`），避免短页或不可滚动页误收起；
 * - 忽略横向主导手势和极小噪声；
 * - 卡片已收起时若页面已到顶部或列表变短导致 `consumed.y == 0`，用户主动向下拉仍允许重新弹出。
 */
internal fun resolveMiniPlayerScrollDelta(
    consumedX: Float,
    consumedY: Float,
    availableX: Float,
    availableY: Float,
    collapsed: Boolean,
    userInput: Boolean
): Float {
    if (abs(consumedY) >= MINI_PLAYER_SCROLL_MIN_DELTA_PX && abs(consumedY) > abs(consumedX)) {
        return consumedY
    }
    if (
        collapsed &&
        userInput &&
        availableY >= MINI_PLAYER_SCROLL_MIN_DELTA_PX &&
        availableY > abs(availableX)
    ) {
        return availableY
    }
    return 0f
}

/**
 * 非对称滞回状态转移：
 * - `deltaY < 0` 表示向下浏览列表（手指上滑），累计达到收起阈值后收起；
 * - `deltaY > 0` 表示向上回看列表（手指下滑），累计达到弹出阈值后弹出；
 * - 朝已满足状态方向滚动时归零累计量，保证反向切换及时响应。
 */
internal fun stepMiniPlayerScrollCollapse(
    collapsed: Boolean,
    accumulatedDeltaPx: Float,
    deltaY: Float,
    collapseThresholdPx: Float,
    expandThresholdPx: Float
): MiniPlayerScrollStepResult {
    if (abs(deltaY) < MINI_PLAYER_SCROLL_MIN_DELTA_PX) {
        return MiniPlayerScrollStepResult(collapsed, accumulatedDeltaPx)
    }
    val safeCollapseThreshold = collapseThresholdPx.coerceAtLeast(1f)
    val safeExpandThreshold = expandThresholdPx.coerceAtLeast(1f)
    return if (!collapsed) {
        if (deltaY > 0f) {
            MiniPlayerScrollStepResult(collapsed = false, accumulatedDeltaPx = 0f)
        } else {
            val next = accumulatedDeltaPx.coerceAtMost(0f) + deltaY
            if (next <= -safeCollapseThreshold) {
                MiniPlayerScrollStepResult(collapsed = true, accumulatedDeltaPx = 0f)
            } else {
                MiniPlayerScrollStepResult(collapsed = false, accumulatedDeltaPx = next)
            }
        }
    } else {
        if (deltaY < 0f) {
            MiniPlayerScrollStepResult(collapsed = true, accumulatedDeltaPx = 0f)
        } else {
            val next = accumulatedDeltaPx.coerceAtLeast(0f) + deltaY
            if (next >= safeExpandThreshold) {
                MiniPlayerScrollStepResult(collapsed = false, accumulatedDeltaPx = 0f)
            } else {
                MiniPlayerScrollStepResult(collapsed = true, accumulatedDeltaPx = next)
            }
        }
    }
}

@Stable
internal class MiniPlayerScrollVisibilityState(
    private val collapseThresholdPx: () -> Float,
    private val expandThresholdPx: () -> Float,
    private val isActive: () -> Boolean
) {
    var collapsed by mutableStateOf(false)
        private set

    private var accumulatedDeltaPx = 0f
    private var ignoreLeftoverFling = false
    private var holds = 0
    private var suppressNextPostScrollEvent = false

    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource
        ): Offset {
            if (suppressNextPostScrollEvent) {
                suppressNextPostScrollEvent = false
                return Offset.Zero
            }
            if (!isActive()) {
                reveal()
                return Offset.Zero
            }
            val userInput = source == NestedScrollSource.UserInput
            if (holds > 0 || (!userInput && ignoreLeftoverFling)) return Offset.Zero
            val deltaY = resolveMiniPlayerScrollDelta(
                consumedX = consumed.x,
                consumedY = consumed.y,
                availableX = available.x,
                availableY = available.y,
                collapsed = collapsed,
                userInput = userInput
            )
            if (deltaY != 0f) step(deltaY)
            return Offset.Zero
        }

        // 恢复卡片以后松手产生的惯性才属于眼前这一页，之前剩下的来自已经离开的页面
        override suspend fun onPreFling(available: Velocity): Velocity {
            ignoreLeftoverFling = false
            return Velocity.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (!ignoreLeftoverFling) accumulatedDeltaPx = 0f
            return Velocity.Zero
        }
    }

    private fun step(deltaY: Float) {
        val next = stepMiniPlayerScrollCollapse(
            collapsed = collapsed,
            accumulatedDeltaPx = accumulatedDeltaPx,
            deltaY = deltaY,
            collapseThresholdPx = collapseThresholdPx(),
            expandThresholdPx = expandThresholdPx()
        )
        collapsed = next.collapsed
        accumulatedDeltaPx = next.accumulatedDeltaPx
    }

    /** 页面没有处理的纵向拖动，只用来找回已经收起的卡片 */
    fun onUnhandledDrag(deltaY: Float) {
        if (collapsed) step(deltaY)
    }

    fun hold(on: Boolean) {
        holds = (holds + if (on) 1 else -1).coerceAtLeast(0)
    }

    fun suppressNextPostScroll() {
        suppressNextPostScrollEvent = true
    }

    fun reveal() {
        accumulatedDeltaPx = 0f
        ignoreLeftoverFling = true
        if (collapsed) {
            collapsed = false
        }
    }
}

/** [active] 在开关关闭、没有歌曲或卡片正给软键盘让位时为 false，这时滚动不影响卡片 */
@Composable
internal fun rememberMiniPlayerScrollVisibilityState(
    active: Boolean,
    showNowPlaying: () -> Boolean
): MiniPlayerScrollVisibilityState {
    val density = LocalDensity.current
    val collapseThresholdPx by rememberUpdatedState(
        with(density) { MINI_PLAYER_SCROLL_COLLAPSE_THRESHOLD.toPx() }
    )
    val expandThresholdPx by rememberUpdatedState(
        with(density) { MINI_PLAYER_SCROLL_EXPAND_THRESHOLD.toPx() }
    )
    val latestActive by rememberUpdatedState(active)
    val latestShowNowPlaying by rememberUpdatedState(showNowPlaying)
    return remember {
        MiniPlayerScrollVisibilityState(
            collapseThresholdPx = { collapseThresholdPx },
            expandThresholdPx = { expandThresholdPx },
            isActive = { latestActive && !latestShowNowPlaying() }
        )
    }
}

/**
 * 不改变导航目的地的页面切换：宿主内的详情页、媒体库的标签、探索页的搜索来源、搜索框里的关键词。
 * [target] 变化后恢复卡片，新的一页可能是空的，没有内容可以上滑；首次组合和看不见的页面不算切换
 */
@Composable
internal fun MiniPlayerRevealOnPageChange(target: () -> Any?) {
    val reveal = LocalMiniPlayerScrollReveal.current ?: return
    val latestReveal by rememberUpdatedState(reveal)
    val pageOnScreen by rememberUpdatedState(LocalPageOnScreen.current)
    val latestTarget by rememberUpdatedState(target)
    LaunchedEffect(Unit) {
        snapshotFlow { latestTarget() }.drop(1).collect {
            if (pageOnScreen) latestReveal()
        }
    }
}

/**
 * 播放页开合、切换页面、旋转或折叠屏幕后恢复卡片。
 * 独立组合作用域，避免路由或播放页状态变化触发整个导航脚手架重组；没启用时不订阅它们
 */
@Composable
internal fun MiniPlayerScrollResetEffect(
    active: Boolean,
    showNowPlaying: () -> Boolean,
    navigationKey: () -> Any?,
    onReveal: () -> Unit
) {
    val latestOnReveal by rememberUpdatedState(onReveal)
    val scene = if (active) {
        val window = LocalConfiguration.current
        listOf(showNowPlaying(), navigationKey(), window.screenWidthDp, window.screenHeightDp)
    } else {
        null
    }
    LaunchedEffect(scene) {
        latestOnReveal()
    }
}
