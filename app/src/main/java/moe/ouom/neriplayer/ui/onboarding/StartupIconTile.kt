package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring
import moe.ouom.neriplayer.ui.theme.neriRoundedShape

/** 引导页卡片左侧的图标；[active] 表示已经打开、装好或允许 */
@Composable
internal fun StartupIconTile(icon: ImageVector, modifier: Modifier = Modifier, active: Boolean = false, size: Dp = 44.dp) {
    val colors = MaterialTheme.colorScheme
    val clean = NeriDesign.isClean
    val resting = if (clean) colors.primary.copy(alpha = 0.1f) else colors.primaryContainer
    val tile by animateColorAsState(if (active) colors.primary else resting, tween(320), label = "startup_icon_tile")
    val tint = when {
        active -> colors.onPrimary
        clean -> colors.primary
        else -> colors.onPrimaryContainer
    }
    Box(
        modifier = modifier.size(size).background(tile, neriRoundedShape(size * 0.32f)),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = icon to tint,
            transitionSpec = {
                (fadeIn(tween(200)) + scaleIn(spring(0.5f, 500f), initialScale = 0.5f)).togetherWith(fadeOut(tween(120)))
            },
            contentKey = { it.first },
            label = "startup_icon_tile_icon"
        ) { (image, color) ->
            Icon(image, contentDescription = null, tint = color, modifier = Modifier.size(size * 0.5f))
        }
    }
}
