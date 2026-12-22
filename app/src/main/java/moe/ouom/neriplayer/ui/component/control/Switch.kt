package moe.ouom.neriplayer.ui.component.control

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch as MaterialSwitch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val TrackWidth = 50.dp
private val TrackHeight = 30.dp
private val ThumbInset = 2.5.dp
private const val ThumbStretch = 0.22f
private const val ThumbShadowAlpha = 0.10f
private const val CommitGraceMs = 500L

private fun knobTarget(checked: Boolean): Float = if (checked) 1f else 0f

/**
 * On/off toggle. Clean: a knob that stretches towards the other side while held, can be dragged
 * across, and never changes size at rest, so the row it sits in reads the same in both states.
 */
@Composable
internal fun Switch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: SwitchColors = if (NeriDesign.isClean) cleanSwitchColors() else SwitchDefaults.colors(),
    thumbContent: (@Composable () -> Unit)? = null
) {
    if (!NeriDesign.isClean) {
        MaterialSwitch(checked, onCheckedChange, modifier, thumbContent, enabled, colors)
        return
    }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    var dragging by remember { mutableStateOf(false) }
    val position = remember { Animatable(knobTarget(checked)) }
    // 拖动提交后，设置项常要等存储写完才回传；这段时间停在新位置，不先弹回去再过来
    val committed = remember { arrayOfNulls<Boolean>(1) }
    LaunchedEffect(checked, dragging) {
        if (dragging) return@LaunchedEffect
        committed[0]?.takeIf { it != checked }?.let { pending ->
            position.animateTo(knobTarget(pending), NeriMotion.snappy())
            delay(CommitGraceMs)
        }
        committed[0] = null
        position.animateTo(knobTarget(checked), NeriMotion.snappy())
    }
    val stretch by animateFloatAsState(
        targetValue = if (enabled && (pressed || dragging)) 1f else 0f,
        animationSpec = NeriMotion.snappy(),
        label = "clean_switch_stretch"
    )
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val touch = if (onCheckedChange == null) Modifier else Modifier
        .minimumInteractiveComponentSize()
        .toggleable(
            value = checked,
            interactionSource = source,
            indication = null,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange
        )
        .switchDrag(checked, enabled, rtl, position, { dragging = it }) { target ->
            committed[0] = target
            onCheckedChange(target)
        }
    Spacer(
        modifier = modifier
            .then(touch)
            .wrapContentSize(Alignment.Center)
            .requiredSize(TrackWidth, TrackHeight)
            .drawBehind { drawSwitch(position.value, stretch, enabled, colors, rtl) }
    )
}

/** A horizontal drag moves the knob directly; releasing past the middle commits the change. */
@Composable
private fun Modifier.switchDrag(
    checked: Boolean,
    enabled: Boolean,
    rtl: Boolean,
    position: Animatable<Float, *>,
    onDragging: (Boolean) -> Unit,
    onCheckedChange: (Boolean) -> Unit
): Modifier {
    val scope = rememberCoroutineScope()
    val travel = with(LocalDensity.current) { (TrackWidth - TrackHeight).toPx() }
    val isChecked by rememberUpdatedState(checked)
    val change by rememberUpdatedState(onCheckedChange)
    val state = rememberDraggableState { delta ->
        val step = (if (rtl) -delta else delta) / travel
        scope.launch { position.snapTo((position.value + step).coerceIn(0f, 1f)) }
    }
    return draggable(
        state = state,
        orientation = Orientation.Horizontal,
        enabled = enabled,
        onDragStarted = { onDragging(true) },
        onDragStopped = {
            val target = position.value > 0.5f
            if (target != isChecked) change(target)
            onDragging(false)
        }
    )
}

private fun DrawScope.drawSwitch(
    position: Float,
    stretch: Float,
    enabled: Boolean,
    colors: SwitchColors,
    rtl: Boolean
) {
    val on = position.coerceIn(0f, 1f)
    val track = if (enabled) {
        lerp(colors.uncheckedTrackColor, colors.checkedTrackColor, on)
    } else {
        lerp(colors.disabledUncheckedTrackColor, colors.disabledCheckedTrackColor, on)
    }
    val thumb = if (enabled) {
        lerp(colors.uncheckedThumbColor, colors.checkedThumbColor, on)
    } else {
        lerp(colors.disabledUncheckedThumbColor, colors.disabledCheckedThumbColor, on)
    }
    drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2f))
    val inset = ThumbInset.toPx()
    val thumbHeight = size.height - inset * 2f
    val thumbWidth = thumbHeight * (1f + ThumbStretch * stretch)
    val travel = size.width - inset * 2f - thumbWidth
    val start = inset + travel * position
    val left = if (rtl) size.width - start - thumbWidth else start
    val radius = CornerRadius(thumbHeight / 2f)
    val lift = 1.dp.toPx()
    // 两层淡色代替真阴影：开关常成排出现，逐个做模糊阴影不划算
    if (enabled) {
        drawRoundRect(
            color = Color.Black.copy(alpha = ThumbShadowAlpha * 0.6f),
            topLeft = Offset(left - lift * 0.6f, inset),
            size = Size(thumbWidth + lift * 1.2f, thumbHeight + lift * 1.4f),
            cornerRadius = CornerRadius(thumbHeight / 2f + lift)
        )
        drawRoundRect(
            color = Color.Black.copy(alpha = ThumbShadowAlpha),
            topLeft = Offset(left, inset + lift * 0.7f),
            size = Size(thumbWidth, thumbHeight),
            cornerRadius = radius
        )
    }
    drawRoundRect(thumb, Offset(left, inset), Size(thumbWidth, thumbHeight), radius)
}

// 主题已配对的前景色能在浅色强调轨道上保持滑块可辨认
@Composable
internal fun cleanSwitchColors(): SwitchColors {
    val colors = MaterialTheme.colorScheme
    return SwitchDefaults.colors(
        checkedThumbColor = colors.onPrimary,
        checkedTrackColor = colors.primary,
        checkedBorderColor = Color.Transparent,
        uncheckedThumbColor = Color.White,
        uncheckedTrackColor = colors.onSurface.copy(alpha = 0.16f),
        uncheckedBorderColor = Color.Transparent,
        disabledCheckedThumbColor = Color.White.copy(alpha = 0.8f),
        disabledCheckedTrackColor = colors.primary.copy(alpha = 0.38f),
        disabledCheckedBorderColor = Color.Transparent,
        disabledUncheckedThumbColor = Color.White.copy(alpha = 0.7f),
        disabledUncheckedTrackColor = colors.onSurface.copy(alpha = 0.08f),
        disabledUncheckedBorderColor = Color.Transparent
    )
}
