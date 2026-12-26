package moe.ouom.neriplayer.ui.component.common

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val numberRuns = Regex("\\d+|\\D+")

/** 文案里的数字逐位滚动，其余文字不动；读屏读到的仍是完整的一句。只有一行，长句子不要用 */
@Composable
internal fun RollingText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface
) {
    val tabular = style.copy(fontFeatureSettings = "tnum")
    val runs = remember(text) { numberRuns.findAll(text).map { it.value }.toList() }
    Row(modifier = modifier.clearAndSetSemantics { this.text = AnnotatedString(text) }) {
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

/** 不带符号的整数，[style] 要用等宽数字，否则滚动时宽度会抖 */
@Composable
internal fun RollingNumber(value: Int, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val digits = value.toString()
    val measurer = rememberTextMeasurer(cacheSize = 1)
    val baseline = remember(measurer, style) { measurer.measure("0", style).firstBaseline.roundToInt() }
    Row(
        // 滚动中的数字会带着自己的基线一起移动，这里固定报静止时的基线，旁边的文字才不会跟着跳；
        // 首行和末行要一起报，两个不相等时列表项会当成多行文字，整行忽高忽低
        modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height, mapOf(FirstBaseline to baseline, LastBaseline to baseline)) {
                placeable.place(0, 0)
            }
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
        label = "rolling-digit"
    ) { (_, shown) ->
        Text(text = shown.toString(), style = style, color = color, maxLines = 1)
    }
}
