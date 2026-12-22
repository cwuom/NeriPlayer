package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.theme.NeriMotion

private const val HINT_VISIBLE_MILLIS = 3_600L
private const val HINT_START_SCALE = 0.86f
private val HintGap = 12.dp
private val HintScreenMargin = 12.dp

/** 第一次开启时贴在按钮上方的小提示，告诉用户长按可以调响度；不拦截任何点击 */
@Composable
internal fun KaraokeHintBubble(onFinished: () -> Unit) {
    val finish by rememberUpdatedState(onFinished)
    val visible = remember { MutableTransitionState(false).apply { targetState = true } }
    LaunchedEffect(Unit) {
        delay(HINT_VISIBLE_MILLIS)
        visible.targetState = false
    }
    if (visible.isIdle && !visible.currentState) {
        LaunchedEffect(Unit) { finish() }
    }
    val density = LocalDensity.current
    val position = remember(density) {
        with(density) { AboveAnchor(HintGap.roundToPx(), HintScreenMargin.roundToPx()) }
    }
    val colors = MaterialTheme.colorScheme
    Popup(popupPositionProvider = position) {
        AnimatedVisibility(
            visibleState = visible,
            enter = fadeIn() + scaleIn(NeriMotion.smooth(), HINT_START_SCALE, transformOrigin = TransformOrigin(0.5f, 1f)),
            exit = fadeOut() + scaleOut(NeriMotion.smooth(), HINT_START_SCALE, transformOrigin = TransformOrigin(0.5f, 1f))
        ) {
            Surface(
                shape = NeriDesign.tokens.controlShape,
                color = colors.inverseSurface,
                contentColor = colors.inverseOnSurface
            ) {
                Text(
                    text = stringResource(CoreCommonR.string.karaoke_enabled_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }
    }
}

/** 居中放在锚点上方，靠近屏幕边缘时往里收 */
internal class AboveAnchor(private val gap: Int, private val margin: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val centered = anchorBounds.center.x - popupContentSize.width / 2
        val furthest = (windowSize.width - margin - popupContentSize.width).coerceAtLeast(margin)
        return IntOffset(
            x = centered.coerceIn(margin, furthest),
            y = (anchorBounds.top - gap - popupContentSize.height).coerceAtLeast(0)
        )
    }
}
