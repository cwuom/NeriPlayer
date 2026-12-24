package moe.ouom.neriplayer.ui.playback.visual.mod

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.ui.ModColors
import moe.ouom.neriplayer.navigation.Destinations

/** 模组运行时给的图标没有核对过，画不出来就当作没有给 */
internal fun usableIconArt(icon: ModIcon): ModIconArt? = try {
    ModIconArt(icon)
} catch (_: IllegalArgumentException) {
    null
}

/** 解析好的图标，路径只解析一次，之后每次绘制只换颜色和大小 */
internal class ModIconArt(icon: ModIcon) {
    private val layers = parse(icon.layers)
    private val selected = icon.selected?.let(::parse) ?: layers

    fun DrawScope.draw(isSelected: Boolean, tint: Color) = scale(size.minDimension / ModIcon.VIEWPORT, Offset.Zero) {
        for (layer in if (isSelected) selected else layers) withTransform({
            translate(layer.source.x, layer.source.y)
            rotate(layer.source.rotate, Offset.Zero)
            scale(layer.source.scale, layer.source.scale, Offset.Zero)
        }) {
            drawPath(layer.path, layer.color ?: tint, alpha = layer.source.alpha.coerceIn(0f, 1f), style = layer.style)
        }
    }

    private class Layer(val source: ModIconLayer) {
        val path: Path = PathParser().parsePathString(source.path).toPath().apply {
            if (source.evenOdd) fillType = PathFillType.EvenOdd
        }
        val color: Color? = source.color?.let { text ->
            Color(requireNotNull(ModColors.parse(text)) { "unknown color $text" })
        }
        val style: DrawStyle =
            source.stroke?.let { Stroke(it.coerceIn(0f, ModIcon.VIEWPORT), cap = StrokeCap.Round, join = StrokeJoin.Round) } ?: Fill
    }

    /** 路径或颜色写错时抛 IllegalArgumentException */
    private fun parse(layers: List<ModIconLayer>): List<Layer> {
        require(layers.size in 1..ModIcon.MAX_LAYERS) { "an icon needs 1 to ${ModIcon.MAX_LAYERS} layers" }
        return layers.map(::Layer)
    }
}

/** 模组给 [slot] 换的图标，没有时返回 null，调用方画原来的 */
@Composable
internal fun modIcon(slot: String): ModIconArt? = LocalModVisuals.current?.icons?.get(slot)

/** 公开给模组的名字，与路由无关：路由以后改了名，已有的模组照样能用 */
internal fun modNavSlot(destination: Destinations): String? = when (destination) {
    Destinations.Home -> "nav.home"
    Destinations.Explore -> "nav.explore"
    Destinations.Library -> "nav.library"
    Destinations.Settings -> "nav.settings"
    else -> null
}

@Composable
internal fun modNavIcon(destination: Destinations): ModIconArt? = modNavSlot(destination)?.let { modIcon(it) }

@Composable
internal fun ModIconImage(
    art: ModIconArt, contentDescription: String?, modifier: Modifier = Modifier, selected: Boolean = false, size: Dp = 24.dp
) {
    val tint = LocalContentColor.current
    val spoken = if (contentDescription == null) Modifier else Modifier.semantics {
        this.contentDescription = contentDescription
        role = Role.Image
    }
    Canvas(modifier.then(spoken).size(size)) { with(art) { draw(selected, tint) } }
}
