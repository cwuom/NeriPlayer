package moe.ouom.neriplayer.ui.component.control

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider as MaterialSlider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val SliderKnob = 24.dp
private val SliderTrackSlot = 10.dp
private val SliderTrackRest = 5.dp
private val SliderTrackHeld = 8.dp
private const val SliderKnobHeldScale = 1.14f

/**
 * Value slider. Clean: a round knob on one continuous capsule that fattens while held, instead of
 * the Material bar thumb with its gap and stop dot. [colors] only applies to Material.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Slider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    showTicks: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: SliderColors = SliderDefaults.colors()
) {
    if (!NeriDesign.isClean) {
        MaterialSlider(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            colors = if (showTicks) colors else colors.copy(
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
                disabledActiveTickColor = Color.Transparent,
                disabledInactiveTickColor = Color.Transparent
            )
        )
        return
    }
    val source = remember { MutableInteractionSource() }
    val dragged by source.collectIsDraggedAsState()
    val pressed by source.collectIsPressedAsState()
    val held by animateFloatAsState(
        targetValue = if (enabled && (dragged || pressed)) 1f else 0f,
        animationSpec = NeriMotion.snappy(),
        label = "clean_slider_held"
    )
    val palette = cleanSliderPalette(enabled)
    MaterialSlider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
        interactionSource = source,
        steps = steps,
        valueRange = valueRange,
        thumb = {
            Spacer(
                Modifier
                    .size(SliderKnob)
                    .graphicsLayer {
                        val scale = 1f + (SliderKnobHeldScale - 1f) * held
                        scaleX = scale
                        scaleY = scale
                        shape = CircleShape
                        shadowElevation = 3.dp.toPx()
                    }
                    .drawBehind { drawCircle(palette.knob) }
            )
        },
        track = { state ->
            Spacer(
                Modifier
                    .fillMaxWidth()
                    .height(SliderTrackSlot)
                    .drawBehind { drawCleanTrack(state, held, palette, showTicks) }
            )
        }
    )
}

private class CleanSliderPalette(
    val knob: Color,
    val active: Color,
    val inactive: Color,
    val activeTick: Color,
    val inactiveTick: Color
)

@Composable
private fun cleanSliderPalette(enabled: Boolean): CleanSliderPalette {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    return remember(colors, enabled) {
        CleanSliderPalette(
            knob = if (enabled) Color.White else Color(0xFFD8D8DC),
            active = if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.28f),
            inactive = colors.onSurface.copy(alpha = if (dark) 0.16f else 0.10f),
            activeTick = colors.onPrimary.copy(alpha = 0.6f),
            inactiveTick = colors.onSurfaceVariant.copy(alpha = 0.5f)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
/** 轨道两端各多画半个滑块宽，和滑块停在尽头时的外沿对齐，也就和上下文字左右对齐。 */
private fun DrawScope.drawCleanTrack(
    state: SliderState,
    held: Float,
    palette: CleanSliderPalette,
    showTicks: Boolean
) {
    val rtl = layoutDirection == LayoutDirection.Rtl
    val span = (state.valueRange.endInclusive - state.valueRange.start).takeIf { it > 0f } ?: 1f
    val fraction = ((state.value - state.valueRange.start) / span).coerceIn(0f, 1f)
    val rest = SliderTrackRest.toPx()
    val thickness = rest + (SliderTrackHeld.toPx() - rest) * held
    val top = (size.height - thickness) / 2f
    val radius = CornerRadius(thickness / 2f)
    val overhang = SliderKnob.toPx() / 2f
    drawRoundRect(palette.inactive, Offset(-overhang, top), Size(size.width + overhang * 2f, thickness), radius)
    if (fraction > 0f) {
        val width = overhang + size.width * fraction
        val start = if (rtl) size.width + overhang - width else -overhang
        drawRoundRect(palette.active, Offset(start, top), Size(width, thickness), radius)
    }
    if (!showTicks) return
    for (index in 1..state.steps) {
        val at = index.toFloat() / (state.steps + 1)
        drawCircle(
            color = if (at <= fraction) palette.activeTick else palette.inactiveTick,
            radius = 1.1.dp.toPx(),
            center = Offset(size.width * if (rtl) 1f - at else at, size.height / 2f)
        )
    }
}
