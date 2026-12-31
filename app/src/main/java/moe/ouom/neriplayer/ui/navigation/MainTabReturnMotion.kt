package moe.ouom.neriplayer.ui.navigation

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

internal val LocalMainTabReturnMotion = compositionLocalOf<MainTabReturnMotion?> { null }

/** 标签页画在 NavHost 外，返回手势松开前路由还没变，位移要跟随栈内占位页的时钟 */
internal class MainTabReturnMotion(private val motion: () -> MainTabNavigationMotionState) {
    private var offset by mutableStateOf<State<Float>?>(null)

    fun offsetFor(heightPx: Int): IntOffset {
        val fraction = offset?.value ?: motion().tabLayerTransform.translationYFraction
        return IntOffset(0, (fraction * heightPx).roundToInt())
    }

    @Composable
    fun Bind(transition: Transition<EnterExitState>) {
        // 只在详情返回时注册，避免给普通标签切换增加一段空动画
        val returning = remember(transition, this) {
            transition.currentState == EnterExitState.PreEnter &&
                motion().backgroundMotion == MainTabBackgroundMotion.COHERENT_EXIT
        }
        if (!returning) return
        val shift = transition.animateFloat(
            transitionSpec = { tween(MAIN_TAB_DETAIL_CLOSE_DURATION_MS, easing = mainTabDetailContentOffsetEasing()) },
            label = "main_tab_return"
        ) { state -> if (state == EnterExitState.Visible) 0f else -1f }
        DisposableEffect(this, shift) {
            offset = shift
            onDispose {
                if (offset === shift) offset = null
            }
        }
    }
}

@Composable
internal fun AnimatedContentScope.BindMainTabReturnMotion() {
    LocalMainTabReturnMotion.current?.Bind(transition)
}
