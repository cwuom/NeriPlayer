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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 一句会变的说明，[text] 为空时收起来不占地方 */
@Composable
internal fun SwappingText(
    text: String?,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start
) {
    AnimatedContent(
        targetState = text,
        modifier = modifier,
        transitionSpec = { swapText() },
        contentAlignment = if (textAlign == TextAlign.Center) Alignment.TopCenter else Alignment.TopStart,
        label = "swapping-text"
    ) { shown ->
        if (shown != null) Text(shown, style = style, color = color, textAlign = textAlign)
    }
}

/** 旧的先淡出，新的从下面一点浮上来，高度跟着平滑变化 */
internal fun <S> AnimatedContentTransitionScope<S>.swapText(): ContentTransform =
    (fadeIn(tween(220, delayMillis = 60)) + slideInVertically(NeriMotion.smooth()) { it / 3 })
        .togetherWith(fadeOut(tween(110)))
        .using(SizeTransform(clip = false) { _, _ -> NeriMotion.smooth() })
