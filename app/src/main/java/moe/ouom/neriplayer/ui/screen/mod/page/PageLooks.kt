package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import moe.ouom.neriplayer.mod.page.PageColor
import moe.ouom.neriplayer.mod.page.ViewStyle
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 左右的边距。装在别的内容块里面时是 0，由外面那一块决定留多少 */
internal val LocalPageInset = compositionLocalOf { 16.dp }

/** 正画在一块有底色的内容上，次要的文字要跟着上面的字的颜色走 */
internal val LocalOnTint = compositionLocalOf { false }

/** 次要的文字用的颜色 */
internal val quietInk: Color
    @Composable @ReadOnlyComposable
    get() = if (LocalOnTint.current) LocalContentColor.current.copy(alpha = 0.72f) else MaterialTheme.colorScheme.onSurfaceVariant

private val schemeColors: Map<String, ColorScheme.() -> Color> = mapOf(
    "primary" to { primary }, "onPrimary" to { onPrimary }, "primaryContainer" to { primaryContainer }, "onPrimaryContainer" to { onPrimaryContainer },
    "secondary" to { secondary }, "onSecondary" to { onSecondary }, "secondaryContainer" to { secondaryContainer },
    "onSecondaryContainer" to { onSecondaryContainer }, "tertiary" to { tertiary }, "onTertiary" to { onTertiary },
    "tertiaryContainer" to { tertiaryContainer }, "onTertiaryContainer" to { onTertiaryContainer },
    "error" to { error }, "onError" to { onError }, "errorContainer" to { errorContainer }, "onErrorContainer" to { onErrorContainer },
    "background" to { background }, "onBackground" to { onBackground }, "surface" to { surface }, "onSurface" to { onSurface },
    "surfaceVariant" to { surfaceVariant }, "onSurfaceVariant" to { onSurfaceVariant }, "surfaceContainerLowest" to { surfaceContainerLowest },
    "surfaceContainerLow" to { surfaceContainerLow }, "surfaceContainer" to { surfaceContainer }, "surfaceContainerHigh" to { surfaceContainerHigh },
    "surfaceContainerHighest" to { surfaceContainerHighest }, "inverseSurface" to { inverseSurface }, "inverseOnSurface" to { inverseOnSurface },
    "inversePrimary" to { inversePrimary }, "outline" to { outline }, "outlineVariant" to { outlineVariant },
    "transparent" to { Color.Transparent }, "black" to { Color.Black }, "white" to { Color.White }
)

/** 模组写的颜色在现在的主题里是什么 */
internal fun ColorScheme.inkOf(color: PageColor): Color {
    val base = color.argb?.let(::Color) ?: schemeColors[color.role]?.invoke(this) ?: onSurface
    return if (color.alpha == 1f) base else base.copy(alpha = base.alpha * color.alpha)
}

/** 盖上 [fill] 以后上面的字用什么颜色。盖得很淡时下面透出来的还是页面，字不用变 */
internal fun ColorScheme.inkOn(fill: Color): Color? = when {
    fill.alpha < 0.5f -> null
    else -> contentColorFor(fill.copy(alpha = 1f)).takeIf { it != Color.Unspecified } ?: if (fill.luminance() > 0.45f) Color.Black else Color.White
}

/** 渐变时按中间的颜色决定 */
internal fun ColorScheme.fillOf(style: ViewStyle): Color? =
    style.gradient?.colors?.let { inkOf(it[it.size / 2]) } ?: style.color?.let(::inkOf)

/** 顺着角度从一头到另一头，正好盖满这一块 */
internal class AngledGradient(private val colors: List<Color>, private val angle: Float) : ShaderBrush() {
    override fun createShader(size: Size): Shader {
        val turn = Math.toRadians(angle.toDouble())
        val along = Offset(cos(turn).toFloat(), sin(turn).toFloat())
        val reach = abs(size.width * along.x) / 2 + abs(size.height * along.y) / 2
        return LinearGradientShader(size.center - along * reach, size.center + along * reach, colors)
    }

    override fun equals(other: Any?) = other is AngledGradient && colors == other.colors && angle == other.angle
    override fun hashCode() = colors.hashCode() * 31 + angle.hashCode()
}

internal fun shapeOf(corners: List<Float>): RoundedCornerShape = when {
    corners.size != 4 -> RoundedCornerShape(0.dp)
    corners.all { it >= ViewStyle.FULL_CORNER } -> CircleShape
    else -> RoundedCornerShape(corners[0].dp, corners[1].dp, corners[2].dp, corners[3].dp)
}

/** 会动的几项。放在画的时候才读，变化的过程里不用重新排版 */
private class BoxMotion(
    val alpha: State<Float>, val rotate: State<Float>, val scale: State<Float>, val x: State<Float>, val y: State<Float>, val color: State<Color>
)

@Composable
private fun rememberBoxMotion(style: ViewStyle, fill: Color, animate: Boolean): BoxMotion {
    if (!animate) return remember(style, fill) {
        BoxMotion(still(style.alpha), still(style.rotate), still(style.scale), still(style.offsetX), still(style.offsetY), still(fill))
    }
    return BoxMotion(
        moving(style.alpha), moving(style.rotate), moving(style.scale), moving(style.offsetX), moving(style.offsetY),
        animateColorAsState(fill, NeriMotion.smooth(), label = "view-color")
    )
}

private fun <T> still(value: T): State<T> = mutableStateOf(value)

@Composable
private fun moving(target: Float): State<Float> = animateFloatAsState(target, NeriMotion.smooth(), label = "view")

/** 圆到底的没有一个准确的数可以慢慢变过去，直接换 */
@Composable
private fun movingCorners(corners: List<Float>): List<Float> =
    if (corners.any { it >= ViewStyle.FULL_CORNER }) corners else corners.map { moving(it).value.coerceAtLeast(0f) }

/** 大小、底色、边框、圆角和内边距，写在内容的外面。[inner] 是点击这类要裁在圆角里面的 */
@Composable
internal fun Modifier.pageBox(style: ViewStyle, animate: Boolean = false, inner: Modifier = Modifier, bare: Shape? = null): Modifier {
    if (style == ViewStyle.Plain) return then(inner)
    val scheme = MaterialTheme.colorScheme
    val motion = rememberBoxMotion(style, style.color?.let(scheme::inkOf) ?: Color.Transparent, animate)
    val corners = if (animate) movingCorners(style.corners) else style.corners
    val shape = remember(corners) { shapeOf(corners) }
    val gradient = style.gradient?.let { AngledGradient(it.colors.map(scheme::inkOf), it.angle) }
    val edges = style.padding
    return moved(style, motion, LocalLayoutDirection.current == LayoutDirection.Rtl).sized(style, animate)
        .then(if (style.shadow > 0f) Modifier.shadow(style.shadow.dp, shape, clip = false) else Modifier)
        .then(if (style.corners.isNotEmpty()) Modifier.clip(shape) else bare?.let { Modifier.clip(it) } ?: Modifier)
        // Android 12 以前没有虚化，照原样画
        .then(if (style.blur == 0f) Modifier else Modifier.blur(style.blur.dp))
        .then(if (style.color == null) Modifier else Modifier.drawBehind { drawRect(motion.color.value) })
        .then(if (gradient == null) Modifier else Modifier.background(gradient))
        .then(style.border?.let { Modifier.border(it.width.dp, scheme.inkOf(it.color), shape) } ?: Modifier)
        .then(inner)
        .then(if (edges.isZero) Modifier else Modifier.padding(edges.left.dp, edges.top.dp, edges.right.dp, edges.bottom.dp))
}

private fun Modifier.moved(style: ViewStyle, motion: BoxMotion, rtl: Boolean): Modifier =
    if (style.alpha == 1f && style.rotate == 0f && style.scale == 1f && style.offsetX == 0f && style.offsetY == 0f && motion.isResting) this
    else graphicsLayer {
        alpha = motion.alpha.value.coerceIn(0f, 1f)
        rotationZ = motion.rotate.value
        scaleX = motion.scale.value
        scaleY = motion.scale.value
        translationX = motion.x.value * density * if (rtl) -1 else 1
        translationY = motion.y.value * density
    }

/** 正在回到原样的过程里还得接着画 */
private val BoxMotion.isResting: Boolean
    get() = alpha.value == 1f && rotate.value == 0f && scale.value == 1f && x.value == 0f && y.value == 0f

@Composable
private fun Modifier.sized(style: ViewStyle, animate: Boolean): Modifier {
    val width = style.width?.dp?.let { rememberSide(it, animate) }
    val height = style.height?.dp?.let { rememberSide(it, animate) }
    return then(if (animate) Modifier.animateContentSize(NeriMotion.smooth()) else Modifier)
        .then(style.width?.part?.let { Modifier.fillMaxWidth(it) } ?: width?.let { Modifier.width(it) } ?: Modifier)
        .then(style.height?.part?.let { Modifier.fillMaxHeight(it) } ?: height?.let { Modifier.height(it) } ?: Modifier)
        .then(style.ratio?.let { Modifier.aspectRatio(it) } ?: Modifier)
}

@Composable
private fun rememberSide(dp: Float, animate: Boolean): Dp =
    if (animate) animateDpAsState(dp.dp, NeriMotion.smooth(), label = "view-side").value else dp.dp

/** 有底色的一块里面，字和图标换成看得清的颜色 */
@Composable
internal fun OnPageFill(style: ViewStyle, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ink = scheme.fillOf(style)?.let(scheme::inkOn) ?: return content()
    CompositionLocalProvider(LocalContentColor provides ink, LocalOnTint provides true, content = content)
}
