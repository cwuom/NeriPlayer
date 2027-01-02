package moe.ouom.neriplayer.ui.component.common

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 一句会变的说明，[text] 为空时收起来不占地方 */
@Composable
internal fun SwappingText(
    text: String?,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start,
    maxLines: Int = Int.MAX_VALUE
) {
    AnimatedContent(
        targetState = text,
        modifier = modifier,
        transitionSpec = { swapText() },
        contentAlignment = if (textAlign == TextAlign.Center) Alignment.TopCenter else Alignment.TopStart,
        label = "swapping-text"
    ) { shown ->
        if (shown != null) Text(shown, style = style, color = color, textAlign = textAlign, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

/** 旧的先淡出，新的从下面一点浮上来，高度跟着平滑变化 */
internal fun <S> AnimatedContentTransitionScope<S>.swapText(): ContentTransform =
    (fadeIn(tween(220, delayMillis = 60)) + slideInVertically(NeriMotion.smooth()) { it / 3 })
        .togetherWith(fadeOut(tween(110)))
        .using(SizeTransform(clip = false) { _, _ -> NeriMotion.smooth() })

/**
 * [swapText] 的新文字滑上来时带着自己的基线一起动，外面的列表项会把它当成多行文字，整行忽高忽低。
 * 切换的每一份文字用 [record] 记下停稳时的基线，外面的 AnimatedContent 用 [report] 一直报这一份
 */
internal class RestingBaselines {
    private var lines = emptyMap<AlignmentLine, Int>()

    /** [staying] 为假的是正在退场的旧文字，不记 */
    fun Modifier.record(staying: Boolean): Modifier = layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        if (staying) lines = mapOf(FirstBaseline to placeable[FirstBaseline], LastBaseline to placeable[LastBaseline])
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    fun Modifier.report(): Modifier = layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height, lines) { placeable.place(0, 0) }
    }
}
