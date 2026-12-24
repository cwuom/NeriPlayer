package moe.ouom.neriplayer.ui.playback.visual.mod

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.ui.ModColors

/** 菜单这类只收 ImageVector 的地方用。整个图标按菜单的颜色着色，写错的图标返回 null */
internal fun modIconVector(icon: ModIcon): ImageVector? = try {
    require(icon.layers.size in 1..ModIcon.MAX_LAYERS)
    ImageVector.Builder("mod", 24.dp, 24.dp, ModIcon.VIEWPORT, ModIcon.VIEWPORT)
        .apply { icon.layers.forEach { layer(it) } }
        .build()
} catch (_: IllegalArgumentException) {
    null
}

/** 清单里 `@icon` 写的，没写或者写错时返回空 */
internal fun manifestIconVector(path: String): ImageVector? = if (path.isEmpty()) null else modIconVector(ModIcon.ofManifest(path))

private fun ImageVector.Builder.layer(layer: ModIconLayer) {
    val nodes = PathParser().parsePathString(layer.path).toNodes()
    val brush = SolidColor(layer.color?.let { requireNotNull(ModColors.parse(it)) }?.let(::Color) ?: Color.Black)
    group(
        rotate = layer.rotate, scaleX = layer.scale, scaleY = layer.scale, translationX = layer.x, translationY = layer.y
    ) {
        addPath(
            pathData = nodes,
            pathFillType = if (layer.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
            fill = brush.takeIf { layer.stroke == null },
            stroke = brush.takeIf { layer.stroke != null },
            strokeLineWidth = layer.stroke?.coerceIn(0f, ModIcon.VIEWPORT) ?: 0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            fillAlpha = layer.alpha.coerceIn(0f, 1f),
            strokeAlpha = layer.alpha.coerceIn(0f, 1f)
        )
    }
}
