package moe.ouom.neriplayer.ui.feedback

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.core.mod.ModSnack

/**
 * 模组的提示条画在哪一层、离屏幕底边多远
 *
 * 应用自己的提示条照常显示，模组的让到它上面去，所以谁也不用等谁。
 * 没有提示条时 [active] 是假的，这时谁也不量自己的位置。位置都是在屏幕上的像素
 */
@Stable
internal class SnackbarRoom {
    /** 正显示着的，和刚收走、还在退场的那一小会儿 */
    var active by mutableStateOf(false)
    var snack by mutableStateOf<ModSnack?>(null)

    /** 底栏和迷你播放器占了多高，侧边的导航栏占了多宽。播放页盖住它们时都是 0 */
    var chrome by mutableStateOf(0.dp)
    var start by mutableStateOf(0.dp)

    /** 主界面的底边在哪里，系统栏和键盘占了其中多少 */
    var bottom by mutableFloatStateOf(0f)
    var system by mutableIntStateOf(0)

    private class Spot(val window: View, val top: Float)

    private val natives = mutableStateMapOf<Any, Spot>()
    private val overlays = mutableStateListOf<Int>()
    private val orders = AtomicInteger(SCENE)

    /** 弹窗和面板按打开的先后编号，主界面是 [SCENE] */
    fun nextOrder(): Int = orders.incrementAndGet()

    fun enter(order: Int) {
        overlays += order
    }

    fun leave(order: Int) {
        overlays -= order
    }

    /** 只有最上面的那一层画，下面的被它盖着 */
    fun isTop(order: Int): Boolean = (overlays.maxOrNull() ?: SCENE) == order

    /** 应用自己的提示条在 [window] 里的顶边，[top] 为空表示它现在没有显示 */
    fun place(key: Any, window: View, top: Float?) {
        if (top == null) natives -= key else natives[key] = Spot(window, top)
    }

    /** 提示条要抬高多少才不挡着别的内容 */
    fun lift(window: View, covered: Int): Float =
        snackbarLift(maxOf(covered, system), bottom, natives.values.filter { it.window === window }.minOfOrNull(Spot::top))

    companion object {
        const val SCENE = 0
    }
}

internal fun snackbarLift(covered: Int, bottom: Float, native: Float?): Float = maxOf(covered.toFloat(), if (native == null) 0f else bottom - native)

/** 权限询问里是空的，那里不能有模组的内容 */
internal val LocalSnackbarRoom = staticCompositionLocalOf<SnackbarRoom?> { SnackbarRoom() }

/** 应用自己的提示条说一声占了哪里 */
@Composable
internal fun Modifier.takesSnackbarRoom(): Modifier {
    val room = LocalSnackbarRoom.current?.takeIf(SnackbarRoom::active) ?: return this
    val window = LocalView.current.rootView
    val key = remember { Any() }
    DisposableEffect(room) { onDispose { room.place(key, window, null) } }
    return onGloballyPositioned { room.place(key, window, it.positionOnScreen().y.takeIf { _ -> it.size.height > 0 }) }
}

/** 主界面的底栏和导航栏占了多少，[tray] 是页面上的多选托盘又占了多高，[covered] 是播放页有没有盖住它们 */
@Composable
internal fun SnackbarChrome(bottom: Dp, start: Dp, tray: () -> Dp = { 0.dp }, covered: () -> Boolean) {
    val room = LocalSnackbarRoom.current?.takeIf(SnackbarRoom::active) ?: return
    val hidden = covered()
    val height = bottom + tray()
    SideEffect {
        room.chrome = if (hidden) 0.dp else height
        room.start = if (hidden) 0.dp else start
    }
}
