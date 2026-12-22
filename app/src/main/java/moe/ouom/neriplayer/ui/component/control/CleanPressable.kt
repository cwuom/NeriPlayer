package moe.ouom.neriplayer.ui.component.control

import androidx.compose.foundation.Indication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.cleanPressScale
import moe.ouom.neriplayer.ui.theme.drawCleanPressHighlight
import moe.ouom.neriplayer.ui.theme.rememberCleanPressProgress

/*
 * Same-named, same-shaped counterparts of the Material controls. The Material style calls straight
 * through to the stock component; the clean style draws its own. Pages import from this package
 * instead of androidx.compose.material3, so neither style can leak into the other.
 *
 * Clean controls share three habits: fills instead of outlines, a press that sinks the whole control
 * instead of a ripple, and state changes that only redraw - never a new layout - while they animate.
 */

internal const val CleanRestFillAlpha = 0.06f
internal const val CleanDisabledContentAlpha = 0.38f

/**
 * Filled control body that sinks as one layer while pressed. [container] is read while drawing, so
 * an animated fill never recomposes the control.
 */
@Composable
internal fun Modifier.cleanPressable(
    onClick: () -> Unit,
    shape: Shape,
    container: () -> Color,
    ink: Color,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    interactionSource: MutableInteractionSource? = null,
    shadowElevation: Dp = 0.dp
): Modifier {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val press = rememberCleanPressProgress(source)
    return graphicsLayer {
        val sink = cleanPressScale(press.value, size, density)
        scaleX = sink
        scaleY = sink
        this.shape = shape
        this.shadowElevation = shadowElevation.toPx()
        clip = true
    }
        .drawBehind {
            drawRect(container())
            drawCleanPressHighlight(press.value, ink)
        }
        .clickable(
            interactionSource = source,
            indication = null,
            enabled = enabled,
            role = role,
            onClick = onClick
        )
}

private const val GlyphPressShrink = 0.12f
private const val GlyphPressDiscAlpha = 0.08f

/** Press feedback for bare icons: the glyph dips while a faint disc fades in behind it. */
internal fun Modifier.cleanGlyphPress(progress: () -> Float, ink: Color): Modifier = drawWithContent {
    val press = progress()
    if (press in -0.001f..0.001f) {
        drawContent()
        return@drawWithContent
    }
    val visible = press.coerceIn(0f, 1f)
    drawCircle(
        color = ink.copy(alpha = GlyphPressDiscAlpha * visible),
        radius = size.minDimension / 2f * (0.86f + 0.14f * visible)
    )
    scale(1f - GlyphPressShrink * press) { this@drawWithContent.drawContent() }
}

/** Material ripple tinted for one control; Clean controls bring their own press and get none. */
@Composable
internal fun neriRipple(
    bounded: Boolean = true,
    radius: Dp = Dp.Unspecified,
    color: Color = Color.Unspecified
): Indication? = if (NeriDesign.isClean) null else ripple(bounded, radius, color)
