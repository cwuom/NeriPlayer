package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 平时和拿到焦点时的底色、字色；[ring] 是焦点外框，铺满底色的按钮不需要 */
@Immutable
internal data class BigSurfaceColors(
    val container: Color,
    val content: Color,
    val focusedContainer: Color,
    val focusedContent: Color,
    val ring: Color = Color.Transparent
)

internal object BigSurfaceDefaults {
    /** 按钮和列表行：拿到焦点整块变亮，隔着客厅也看得出来 */
    @Composable
    fun filled(): BigSurfaceColors = with(MaterialTheme.colorScheme) {
        BigSurfaceColors(
            container = onSurface.copy(alpha = 0.09f),
            content = onSurface,
            focusedContainer = onSurface,
            focusedContent = surface
        )
    }

    /** 没有焦点时不画底，用在长列表和侧栏 */
    @Composable
    fun quiet(): BigSurfaceColors = filled().copy(container = Color.Transparent)

    /** 封面卡片：封面本身很花，用外框标出焦点 */
    @Composable
    fun card(): BigSurfaceColors = with(MaterialTheme.colorScheme) {
        BigSurfaceColors(
            container = Color.Transparent,
            content = onSurface,
            focusedContainer = onSurface.copy(alpha = 0.14f),
            focusedContent = onSurface,
            ring = onSurface
        )
    }

    /** 播放键，一眼就能找到 */
    @Composable
    fun accent(): BigSurfaceColors = with(MaterialTheme.colorScheme) {
        BigSurfaceColors(container = primary, content = onPrimary, focusedContainer = onSurface, focusedContent = surface)
    }

    @Composable
    fun selected(): BigSurfaceColors = with(MaterialTheme.colorScheme) {
        BigSurfaceColors(
            container = primary.copy(alpha = 0.24f),
            content = onSurface,
            focusedContainer = onSurface,
            focusedContent = surface
        )
    }
}

private val BigScaleSpring = NeriMotion.spring<Float>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
private const val DisabledAlpha = 0.4f

/**
 * 电视和车机界面里所有能按的东西都由它画
 *
 * 确定键单击，长按确定键或按菜单键走 [onLongClick]；触摸屏和鼠标同样能用
 */
@Composable
internal fun BigSurface(
    onClick: () -> Unit,
    shape: Shape,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    focusKey: String? = null,
    enabled: Boolean = true,
    colors: BigSurfaceColors = BigSurfaceDefaults.filled(),
    focusedScale: Float = 1.05f,
    ringWidth: Dp = 2.5.dp,
    role: Role = Role.Button,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.(focused: Boolean) -> Unit
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val pressed by interactions.collectIsPressedAsState()
    val input = LocalInputModeManager.current
    val focus = LocalFocusManager.current
    val sounds = LocalBigKeySounds.current
    val click = {
        // 手指操作时只有输入框占着焦点，点别的东西就当作输完了
        if (input.inputMode == InputMode.Touch) focus.clearFocus() else sounds?.onSelect()
        onClick()
    }
    val longClick = onLongClick?.let { action ->
        {
            if (input.inputMode != InputMode.Touch) sounds?.onSelect()
            action()
        }
    }
    val scale = animateFloatAsState(bigScale(focused, pressed, focusedScale), BigScaleSpring, label = "big_scale")
    val container = animateColorAsState(if (focused) colors.focusedContainer else colors.container, label = "big_container")
    // 字色等底色走过一半再换，先换的话有一瞬间字和底一样深
    val glow = animateFloatAsState(if (focused) 1f else 0f, label = "big_glow")
    val lit by remember { derivedStateOf { glow.value > 0.5f } }
    Box(
        modifier = modifier
            .zIndex(if (focused) 1f else 0f)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .alpha(if (enabled) 1f else DisabledAlpha)
            .clip(shape)
            .background(container.value, shape)
            .border(ringWidth, if (focused) colors.ring else Color.Transparent, shape)
            .bigFocusKey(focusKey)
            .onKeyEvent { event -> longClick != null && event.opensItemMenu(longClick) }
            .combinedClickable(
                interactionSource = interactions,
                indication = null,
                enabled = enabled,
                role = role,
                onLongClick = longClick,
                onClick = click
            ),
        contentAlignment = contentAlignment
    ) {
        CompositionLocalProvider(LocalContentColor provides if (lit) colors.focusedContent else colors.content) {
            content(focused)
        }
    }
}

/** 很多盒子的遥控器带菜单键，按它和长按确定键一样 */
internal fun KeyEvent.opensItemMenu(show: () -> Unit): Boolean {
    if (key != Key.Menu) return false
    if (type == KeyEventType.KeyUp) show()
    return true
}

internal fun bigScale(focused: Boolean, pressed: Boolean, focusedScale: Float): Float = when {
    pressed -> (focusedScale - 0.04f).coerceAtLeast(0.96f)
    focused -> focusedScale
    else -> 1f
}
