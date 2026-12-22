package moe.ouom.neriplayer.ui.component.control

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material3.Checkbox as MaterialCheckbox
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton as MaterialRadioButton
import androidx.compose.material3.TriStateCheckbox as MaterialTriStateCheckbox
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val MarkSize = 22.dp
private val MarkRing = 1.6.dp
private val MarkTick = 2.2.dp
private const val MarkRestRingAlpha = 0.28f
private const val MarkDisabledRingAlpha = 0.14f

/** Multi-select mark. [colors] only applies to Material; Clean always draws the round accent tick. */
@Composable
internal fun Checkbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: CheckboxColors = CheckboxDefaults.colors()
) {
    if (NeriDesign.isClean) {
        CleanTickMark(
            state = ToggleableState(checked),
            onClick = onCheckedChange?.let { change -> { change(!checked) } },
            modifier = modifier,
            enabled = enabled
        )
    } else {
        MaterialCheckbox(checked, onCheckedChange, modifier, enabled, colors)
    }
}

@Composable
internal fun TriStateCheckbox(
    state: ToggleableState,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    if (NeriDesign.isClean) {
        CleanTickMark(state, onClick, modifier, enabled)
    } else {
        MaterialTriStateCheckbox(state, onClick, modifier, enabled)
    }
}

/** Single-choice mark. Clean: the ring itself thickens inwards into the chosen dot. */
@Composable
internal fun RadioButton(
    selected: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    if (!NeriDesign.isClean) {
        MaterialRadioButton(selected, onClick, modifier, enabled)
        return
    }
    val colors = MaterialTheme.colorScheme
    val chosen by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = NeriMotion.snappy(),
        label = "clean_radio"
    )
    val rest = colors.onSurface.copy(alpha = if (enabled) MarkRestRingAlpha else MarkDisabledRingAlpha)
    val active = if (enabled) colors.primary else colors.onSurface.copy(alpha = CleanDisabledContentAlpha)
    val source = remember { MutableInteractionSource() }
    val interaction = if (onClick == null) Modifier else Modifier
        .minimumInteractiveComponentSize()
        .selectable(
            selected = selected,
            interactionSource = source,
            indication = null,
            enabled = enabled,
            role = Role.RadioButton,
            onClick = onClick
        )
    Spacer(
        modifier = modifier
            .then(interaction)
            // 外面给的点按区域再大，标记本身也保持原来的大小
            .wrapContentSize()
            .padding(1.dp)
            .size(MarkSize)
            .drawWithCache {
                val radius = size.minDimension / 2f
                val thin = MarkRing.toPx()
                val thick = radius * 0.62f
                onDrawBehind {
                    val progress = chosen
                    val ring = thin + (thick - thin) * progress
                    drawCircle(
                        color = lerp(rest, active, progress.coerceIn(0f, 1f)),
                        radius = radius - ring / 2f,
                        style = Stroke(ring)
                    )
                }
            }
    )
}

/** Ring that fills with the accent while the tick is written stroke by stroke. */
@Composable
private fun CleanTickMark(
    state: ToggleableState,
    onClick: (() -> Unit)?,
    modifier: Modifier,
    enabled: Boolean
) {
    val colors = MaterialTheme.colorScheme
    val fill by animateFloatAsState(
        targetValue = if (state == ToggleableState.Off) 0f else 1f,
        animationSpec = NeriMotion.snappy(),
        label = "clean_tick_fill"
    )
    val dash by animateFloatAsState(
        targetValue = if (state == ToggleableState.Indeterminate) 1f else 0f,
        animationSpec = NeriMotion.smooth(),
        label = "clean_tick_dash"
    )
    val rest = colors.onSurface.copy(alpha = if (enabled) MarkRestRingAlpha else MarkDisabledRingAlpha)
    val active = if (enabled) colors.primary else colors.onSurface.copy(alpha = CleanDisabledContentAlpha)
    val ink = if (enabled) colors.onPrimary else colors.surface
    val source = remember { MutableInteractionSource() }
    val interaction = if (onClick == null) Modifier else Modifier
        .minimumInteractiveComponentSize()
        .triStateToggleable(
            state = state,
            interactionSource = source,
            indication = null,
            enabled = enabled,
            role = Role.Checkbox,
            onClick = onClick
        )
    Spacer(
        modifier = modifier
            .then(interaction)
            // 外面给的点按区域再大，标记本身也保持原来的大小
            .wrapContentSize()
            .padding(1.dp)
            .size(MarkSize)
            .tickMark(fill = { fill }, dash = { dash }, rest = rest, active = active, ink = ink)
    )
}

private fun Modifier.tickMark(
    fill: () -> Float,
    dash: () -> Float,
    rest: Color,
    active: Color,
    ink: Color
): Modifier = drawWithCache {
    val radius = size.minDimension / 2f
    val ring = MarkRing.toPx()
    val tick = Path().apply {
        moveTo(size.width * 0.285f, size.height * 0.515f)
        lineTo(size.width * 0.435f, size.height * 0.660f)
        lineTo(size.width * 0.715f, size.height * 0.360f)
    }
    val measure = PathMeasure().apply { setPath(tick, false) }
    val written = Path()
    val pen = Stroke(MarkTick.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    onDrawBehind {
        val progress = fill()
        drawCircle(rest, radius - ring / 2f, style = Stroke(ring))
        if (progress <= 0.001f) return@onDrawBehind
        drawCircle(active, radius * progress.coerceAtMost(1.04f))
        val lineAmount = dash().coerceIn(0f, 1f)
        val tickAmount = ((progress - 0.25f) / 0.75f).coerceIn(0f, 1f) * (1f - lineAmount)
        if (tickAmount > 0.01f) {
            written.rewind()
            measure.getSegment(0f, measure.length * tickAmount, written, true)
            drawPath(written, ink, style = pen)
        }
        if (lineAmount > 0.01f) {
            val half = size.width * 0.2f * lineAmount
            drawLine(
                color = ink,
                start = Offset(center.x - half, center.y),
                end = Offset(center.x + half, center.y),
                strokeWidth = pen.width,
                cap = StrokeCap.Round
            )
        }
    }
}
