package moe.ouom.neriplayer.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

internal val LocalMainTabReturnMotion = compositionLocalOf<MainTabReturnMotion?> { null }

/** 标签页在 NavHost 外绘制，手势打断开场时要跟着详情页实际排版的位置走 */
internal class MainTabReturnMotion(private val motion: () -> MainTabNavigationMotionState) {
    private var host: LayoutCoordinates? = null
    private var detailTop by mutableStateOf<Int?>(null)
    private var tabCount by mutableIntStateOf(0)
    private var drawerReveal by mutableStateOf<State<Float>?>(null)

    val hostModifier = Modifier.onPlaced { host = it }
    val detailModifier = Modifier.onPlaced { page ->
        val root = host
        if (tabCount > 0 && root?.isAttached == true) {
            detailTop = root.localPositionOf(page, Offset.Zero).y.roundToInt()
        }
    }

    fun offsetFor(heightPx: Int): IntOffset {
        val y = detailTop?.let { it - heightPx }
            ?: (motion().tabLayerTransform.translationYFraction * heightPx).roundToInt()
        return IntOffset(0, y)
    }

    @Composable
    fun BindClosingDrawer(reveal: State<Float>) {
        // 共用抽屉的动画状态，等详情页重组后再复制进度会让底层慢一帧
        DisposableEffect(this, reveal) {
            drawerReveal = reveal
            onDispose {
                if (drawerReveal === reveal) drawerReveal = null
            }
        }
    }

    fun tabMotion(): MainTabNavigationMotionState {
        // 详情之间返回时，主标签仍在两页下面
        if (tabCount == 0) return motion()
        val reveal = drawerReveal?.value ?: return motion()
        return resolveMainTabNavigationMotionState(MainTabBackgroundMotion.DRAWER_SINK, 1f - reveal)
    }

    @Composable
    fun Bind() {
        DisposableEffect(this) {
            // 连续切换标签时新旧占位页可能同时在场，最后一个离开才清掉位移
            tabCount++
            onDispose {
                tabCount--
                if (tabCount == 0) detailTop = null
            }
        }
    }
}

@Composable
internal fun BindMainTabReturnMotion() {
    LocalMainTabReturnMotion.current?.Bind()
}
