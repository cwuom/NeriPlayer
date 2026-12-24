package moe.ouom.neriplayer.ui.screen.mod.snack

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.core.mod.AppModSnackbars
import moe.ouom.neriplayer.core.mod.ModSnack
import moe.ouom.neriplayer.ui.feedback.LocalSnackbarRoom
import moe.ouom.neriplayer.ui.feedback.SnackbarRoom
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 主界面上的那一层，在每个页面和播放页的上面。弹窗和面板是另外的窗口，由 [ModSnackbarOverlay] 接着画 */
@Composable
internal fun ModSnackbarLayer(snackbars: AppModSnackbars) {
    val room = LocalSnackbarRoom.current ?: return
    LifecycleStartEffect(snackbars) {
        val scene = snackbars.attach()
        onStopOrDispose { scene.close() }
    }
    val snack by snackbars.shown.collectAsStateWithLifecycle()
    LaunchedEffect(snack) {
        room.snack = snack
        if (snack == null && room.active) delay(LEAVING)
        room.active = snack != null
    }
    DisposableEffect(room) {
        onDispose {
            room.snack = null
            room.active = false
        }
    }
    if (room.active) SceneSnackbar(room)
}

@Composable
private fun SceneSnackbar(room: SnackbarRoom) {
    val density = LocalDensity.current
    val window = LocalView.current.rootView
    val system = WindowInsets.navigationBars.union(WindowInsets.ime).getBottom(density)
    SideEffect { room.system = system }
    val stage = rememberSnackStage(room, SnackbarRoom.SCENE)
    val lift = rememberLift(room.lift(window, with(density) { room.chrome.roundToPx() }), stage)
    val start by animateDpAsState(room.start, NeriMotion.smooth(), label = "snackbar-start")
    Box(
        Modifier.fillMaxSize().onGloballyPositioned { room.bottom = it.positionOnScreen().y + it.size.height }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(start = start),
        contentAlignment = Alignment.BottomCenter
    ) { stage.Snackbars(Modifier.offset { IntOffset(0, -lift.value.roundToInt()) }) }
}

/** 每个弹窗和面板里都有。平时只记一个编号，最上面的那个才画 */
@Composable
internal fun ModSnackbarOverlay() {
    val room = LocalSnackbarRoom.current ?: return
    val order = remember(room) { room.nextOrder() }
    if (room.active) OverlaySnackbar(room, order)
}

@Composable
private fun OverlaySnackbar(room: SnackbarRoom, order: Int) {
    DisposableEffect(room, order) {
        room.enter(order)
        onDispose { room.leave(order) }
    }
    val stage = rememberSnackStage(room, order)
    val lift = rememberLift(room.lift(LocalView.current.rootView, covered = 0), stage)
    // 弹窗可能只有屏幕中间那么大，底部不在它里面，所以另开一个窗口
    if (stage.isShowing) SnackbarWindow({ lift.value.roundToInt() }, room) { stage.Snackbars() }
}

/** 权限询问开着时自己占着最上面的一层，什么也不画。正显示的提示条先收起来，不会和询问混在一起 */
@Composable
internal fun ModSnackbarCurtain() {
    val room = LocalSnackbarRoom.current ?: return
    DisposableEffect(room) {
        val order = room.nextOrder()
        room.enter(order)
        onDispose { room.leave(order) }
    }
}

private val Transition<ModSnack?>.isShowing: Boolean get() = currentState != null || targetState != null

/** 头两帧先量好位置和有哪些弹窗开着，出场时就在该在的地方 */
@Composable
private fun rememberSnackStage(room: SnackbarRoom, order: Int): Transition<ModSnack?> {
    val state = remember { MutableTransitionState<ModSnack?>(null) }
    var measured by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        repeat(2) { withFrameNanos {} }
        measured = true
    }
    state.targetState = room.snack.takeIf { measured && room.isTop(order) }
    return rememberTransition(state, label = "mod-snackbar")
}

/** 应用自己的提示条出现、键盘弹出或者播放页打开时滑过去，还没显示时直接到位 */
@Composable
private fun rememberLift(target: Float, stage: Transition<ModSnack?>): State<Float> {
    val lift = remember { Animatable(target) }
    val showing = stage.isShowing
    LaunchedEffect(target, showing) { if (showing) lift.animateTo(target, NeriMotion.smooth()) else lift.snapTo(target) }
    return lift.asState()
}

/** 出场、换成下一条和退场和应用自己的提示条一样，原地变大变淡 */
@Composable
private fun Transition<ModSnack?>.Snackbars(modifier: Modifier = Modifier) = AnimatedContent(
    modifier, contentAlignment = Alignment.BottomCenter,
    transitionSpec = {
        (fadeIn(NeriMotion.smooth()) + scaleIn(NeriMotion.smooth(), initialScale = 0.88f))
            .togetherWith(fadeOut(NeriMotion.snappy()) + scaleOut(NeriMotion.snappy(), targetScale = 0.94f)) using null
    }
) { snack -> if (snack != null) ModSnackbarCard(snack) }

private val LEAVING = 700.milliseconds
