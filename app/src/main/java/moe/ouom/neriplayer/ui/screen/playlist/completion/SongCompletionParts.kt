package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 歌名、封面、歌词并排，点一下选上或取消；选项页和核对时是同一个样子，认一次就会用 */
@Composable
internal fun SongCompletionPartTiles(
    parts: Collection<SongCompletionPart>,
    selected: Set<SongCompletionPart>,
    onSelect: (SongCompletionPart, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        parts.forEach { part ->
            PartTile(
                part = part,
                selected = part in selected,
                onSelect = { onSelect(part, it) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        }
    }
}

/** 选上后底色铺满、圆角变大；都在绘制时变，切换不会重新排版 */
@Composable
private fun PartTile(part: SongCompletionPart, selected: Boolean, onSelect: (Boolean) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val fill = animateColorAsState(
        if (selected) colors.primaryContainer else colors.surfaceContainerHighest.copy(alpha = 0.6f), NeriMotion.smooth(), "part-fill"
    )
    val content by animateColorAsState(
        if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant, NeriMotion.smooth(), "part-content"
    )
    val corner = animateDpAsState(if (selected) 24.dp else 16.dp, NeriMotion.smooth(), "part-corner")
    Column(
        modifier = modifier
            .pressScale(interaction)
            .graphicsLayer {
                shape = RoundedCornerShape(corner.value)
                clip = true
            }
            .drawBehind { drawRect(fill.value) }
            .toggleable(selected, interaction, LocalIndication.current, role = Role.Checkbox) {
                context.performHapticFeedback()
                onSelect(it)
            }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(part.icon, contentDescription = null, tint = content, modifier = Modifier.size(22.dp))
            Spacer(Modifier.weight(1f))
            DrawnCheck(selected)
        }
        Text(stringResource(part.label), style = MaterialTheme.typography.labelLarge, color = content, maxLines = 2)
    }
}

internal val SongCompletionPart.icon: ImageVector
    get() = when (this) {
        SongCompletionPart.NAMES -> Icons.Outlined.PersonOutline
        SongCompletionPart.COVER -> Icons.Outlined.Image
        SongCompletionPart.LYRICS -> Icons.Outlined.Lyrics
    }

/**
 * 没选时是一圈细线，选上后从中间填满，再把勾一笔画出来
 *
 * [partial] 只选了一部分时，勾压平成一横；[drawIn] 为真时，一出现就从头画一遍，用在刚刚做完的歌上
 */
@Composable
internal fun DrawnCheck(
    checked: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    partial: Boolean = false,
    color: Color = MaterialTheme.colorScheme.primary,
    onColor: Color = MaterialTheme.colorScheme.onPrimary,
    drawIn: Boolean = false
) {
    val ring = MaterialTheme.colorScheme.outline
    val progress = remember { Animatable(if (checked && !drawIn) 1f else 0f) }
    LaunchedEffect(checked) { progress.animateTo(if (checked) 1f else 0f, if (checked) NeriMotion.bouncy() else NeriMotion.smooth()) }
    val flat = animateFloatAsState(if (partial) 1f else 0f, NeriMotion.smooth(), label = "check-flat")
    Canvas(modifier.size(size)) {
        val filled = progress.value
        val radius = this.size.minDimension / 2f
        val line = 1.5.dp.toPx()
        drawCircle(ring, radius - line / 2f, alpha = (1f - filled).coerceIn(0f, 1f), style = Stroke(line))
        if (filled > 0f) {
            drawCircle(color, radius * filled)
            drawTick(onColor, ((filled - TICK_STARTS_AT) / (1f - TICK_STARTS_AT)).coerceIn(0f, 1f), flat.value)
        }
    }
}

private const val TICK_STARTS_AT = 0.4f

/** 勾由一短一长两笔组成，[drawn] 是画了多长，[flat] 是压平了多少 */
private fun DrawScope.drawTick(color: Color, drawn: Float, flat: Float) {
    if (drawn <= 0f) return
    fun at(tick: Offset, dash: Offset) = lerp(tick, dash, flat).let { Offset(it.x * size.width, it.y * size.height) }
    val start = at(Offset(0.29f, 0.52f), Offset(0.3f, 0.5f))
    val corner = at(Offset(0.44f, 0.67f), Offset(0.5f, 0.5f))
    val end = at(Offset(0.72f, 0.36f), Offset(0.7f, 0.5f))
    val short = hypot(corner.x - start.x, corner.y - start.y)
    val long = hypot(end.x - corner.x, end.y - corner.y)
    val length = (short + long) * drawn
    val width = size.minDimension * 0.1f
    drawLine(color, start, start + (corner - start) * (length / short).coerceAtMost(1f), width, StrokeCap.Round)
    if (length > short) drawLine(color, corner, corner + (end - corner) * ((length - short) / long), width, StrokeCap.Round)
}

/** 上下还有内容时，边缘渐渐淡掉，而不是一刀切断 */
internal fun Modifier.scrollEdgeFade(state: ScrollableState, height: Dp = 20.dp): Modifier = composed {
    val above = animateFloatAsState(if (state.canScrollBackward) 1f else 0f, NeriMotion.smooth(), label = "fade-above")
    val below = animateFloatAsState(if (state.canScrollForward) 1f else 0f, NeriMotion.smooth(), label = "fade-below")
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val band = Size(size.width, height.toPx().coerceAtMost(size.height / 2f))
        fun dimmed(amount: Float) = Color.Black.copy(alpha = (1f - amount).coerceIn(0f, 1f))
        drawRect(Brush.verticalGradient(listOf(dimmed(above.value), Color.Black), 0f, band.height), Offset.Zero, band, blendMode = BlendMode.DstIn)
        val edge = size.height - band.height
        drawRect(
            Brush.verticalGradient(listOf(Color.Black, dimmed(below.value)), edge, size.height), Offset(0f, edge), band, blendMode = BlendMode.DstIn
        )
    }
}

/** 按住时略微缩一点，松手弹回来 */
internal fun Modifier.pressScale(interaction: InteractionSource): Modifier = composed {
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) 0.96f else 1f, NeriMotion.snappy(), label = "press-scale")
    graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}
