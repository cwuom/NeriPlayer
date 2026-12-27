package moe.ouom.neriplayer.ui.bigscreen.player

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurface
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceDefaults
import moe.ouom.neriplayer.ui.component.common.MorphIcon
import moe.ouom.neriplayer.ui.theme.NeriMotion

private const val RestAlpha = 0.55f
private val DotRadius = 2.dp
private val DotInset = 4.dp

/** 图标占按钮多大 */
internal const val GlyphShare = 0.56f

/**
 * 播放页的图标按钮：平时没有底色，拿到焦点才变成实心的圆
 *
 * [on] 为空时只是一个动作；开关类的关着时暗一点，开着时全亮，下面多一个小点
 */
@Composable
internal fun BigGlyphButton(
    icon: ImageVector, label: String, onClick: () -> Unit, size: Dp, modifier: Modifier = Modifier, on: Boolean? = null, enabled: Boolean = true
) {
    val lit = animateFloatAsState(if (on == false) 0f else 1f, NeriMotion.smooth(), label = "big_glyph_lit")
    val dot = animateFloatAsState(if (on == true) 1f else 0f, NeriMotion.bouncy(), label = "big_glyph_dot")
    BigSurface(
        onClick = onClick,
        shape = CircleShape,
        enabled = enabled,
        colors = BigSurfaceDefaults.quiet(),
        focusedScale = 1.1f,
        modifier = modifier.size(size).semantics {
            contentDescription = label
            if (on != null) selected = on
        }
    ) { focused ->
        val color = LocalContentColor.current
        val tint = if (focused) color else color.copy(alpha = RestAlpha + (1f - RestAlpha) * lit.value.coerceIn(0f, 1f))
        MorphIcon(icon, size * GlyphShare, tint = tint)
        BigStateDot(tint, { dot.value }, Modifier.matchParentSize())
    }
}

@Composable
private fun BigStateDot(color: Color, shown: () -> Float, modifier: Modifier) = Box(
    modifier.drawBehind {
        val radius = DotRadius.toPx() * shown()
        if (radius > 0f) drawCircle(color, radius, Offset(size.width / 2, size.height - DotInset.toPx() - DotRadius.toPx()))
    }
)

@StringRes
internal fun bigRepeatLabel(mode: Int): Int = when (mode) {
    Player.REPEAT_MODE_ONE -> CoreCommonR.string.playlist_mode_repeat_one
    Player.REPEAT_MODE_ALL -> CoreCommonR.string.playlist_mode_repeat_all
    else -> CoreCommonR.string.playlist_mode_repeat_off
}
