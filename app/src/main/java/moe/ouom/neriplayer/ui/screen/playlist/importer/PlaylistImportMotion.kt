package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.theme.NeriMotion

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
