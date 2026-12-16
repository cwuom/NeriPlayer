package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val numberRuns = Regex("\\d+|\\D+")

/** 文案里的数字逐位滚动，其余文字不动；读屏读到的仍是完整的一句 */
@Composable
internal fun ImportRollingText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface
) {
    val tabular = style.copy(fontFeatureSettings = "tnum")
    val runs = remember(text) { numberRuns.findAll(text).map { it.value }.toList() }
    Row(modifier = modifier.clearAndSetSemantics { contentDescription = text }) {
        runs.forEachIndexed { index, run ->
            key(index) {
                val number = run.toIntOrNull()
                if (number == null) {
                    Text(text = run, modifier = Modifier.alignByBaseline(), style = tabular, color = color, maxLines = 1)
                } else {
                    RollingNumber(number, tabular, color, Modifier.alignByBaseline())
                }
            }
        }
    }
}

@Composable
private fun RollingNumber(value: Int, style: TextStyle, color: Color, modifier: Modifier) {
    val digits = value.toString()
    val measurer = rememberTextMeasurer(cacheSize = 1)
    val baseline = remember(measurer, style) { measurer.measure("0", style).firstBaseline.roundToInt() }
    Row(
        // 滚动中的数字会带着自己的基线一起移动，这里固定报静止时的基线，旁边的文字才不会跟着跳
        modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height, mapOf(FirstBaseline to baseline)) { placeable.place(0, 0) }
        }
    ) {
        digits.forEachIndexed { index, digit ->
            // 从个位往左编号，进位多出来的是最高位，原有的数位不会重建
            key(digits.length - index) { RollingDigit(value, digit, style, color) }
        }
    }
}

/** 数字变大时往上翻，变小时往下翻 */
@Composable
private fun RollingDigit(value: Int, digit: Char, style: TextStyle, color: Color) {
    AnimatedContent(
        targetState = value to digit,
        contentKey = { it.second },
        transitionSpec = {
            val direction = if (targetState.first >= initialState.first) 1 else -1
            (slideInVertically(NeriMotion.smooth()) { it * direction * 2 / 3 } + fadeIn(tween(160)))
                .togetherWith(slideOutVertically(NeriMotion.smooth()) { -it * direction * 2 / 3 } + fadeOut(tween(110)))
                .using(SizeTransform(clip = false))
        },
        label = "playlist-import-digit"
    ) { (_, shown) ->
        Text(text = shown.toString(), style = style, color = color, maxLines = 1)
    }
}

/** 首次出现时依次浮上来，之后内容再变不重播 */
@Composable
internal fun Modifier.importStagger(index: Int): Modifier {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(index * 38L)
        progress.animateTo(1f, NeriMotion.smooth())
    }
    return graphicsLayer {
        alpha = progress.value.coerceIn(0f, 1f)
        translationY = (1f - progress.value) * 14.dp.toPx()
    }
}

private val TopFadeHeight = 8.dp

/** 滚动内容在标题栏下和操作区附近渐隐；最下面 [clear] 这一段完全不画 */
internal fun Modifier.importEdgeFade(bottom: Dp, clear: Dp = 0.dp): Modifier =
    graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
        drawContent()
        val end = size.height - clear.toPx()
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Black, Color.Transparent),
                startY = end - bottom.toPx(),
                endY = end
            ),
            blendMode = BlendMode.DstIn
        )
        val top = TopFadeHeight.toPx()
        drawRect(
            brush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = 0f, endY = top),
            size = Size(size.width, top),
            blendMode = BlendMode.DstIn
        )
    }

/** 按下时轻微收缩 */
@Composable
internal fun Modifier.importPressScale(interactionSource: MutableInteractionSource, enabled: Boolean = true): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.965f else 1f,
        animationSpec = NeriMotion.snappy(),
        label = "playlist-import-press"
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
