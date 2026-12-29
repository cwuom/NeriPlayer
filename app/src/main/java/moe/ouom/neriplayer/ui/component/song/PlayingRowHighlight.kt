package moe.ouom.neriplayer.ui.component.song

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.materialkolor.hct.Hct
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.LocalNeriTargetColorScheme
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 行铺满整个屏宽时的左右边距，列表自己已经留了边距的传 0 */
internal val PlayingRowInset = 8.dp
private val PlayingRowVerticalInset = 2.dp
internal const val PLAYING_ROW_FADE_MILLIS = 220
/** 和首页卡片盖在壁纸上时一样 */
internal const val WALLPAPER_CONTAINER_ALPHA = 0.82f

private const val CONTAINER_CHROMA = 9.0
private const val ACCENT_CHROMA = 48.0
/** HCT 的明度差到 50，对比度就有 4.5。标签自己还垫着一层淡淡的强调色，要多留一些 */
private const val READABLE_TONE_GAP = 58.0

/** 正在播放那一行的底色，以及上面的歌名、跳动条和标签共用的强调色 */
@Immutable
internal data class PlayingRowColors(val container: Color, val accent: Color)

/**
 * 给正在播放的那一行垫一层淡色圆角底，滑动列表时一眼能找到
 *
 * 每一行都要带着它，换歌时才能一行淡出、一行淡入。平常的行什么都不画，也不起协程，
 * [accent] 变色时它们也不会重画，长列表滚动时没有额外开销
 */
@Composable
internal fun Modifier.playingRowHighlight(
    current: Boolean,
    accent: Color,
    inset: Dp = PlayingRowInset
): Modifier = this then PlayingRowHighlightElement(
    current, if (current) playingRowContainerColor(accent) else Color.Unspecified, inset, NeriDesign.tokens.cardShape
)

/** 有壁纸时底色透一点，不把壁纸整块盖住 */
@Composable
private fun playingRowContainerColor(accent: Color): Color = rememberPlayingRowColors(accent).container
    .let { if (LocalHasCustomBackground.current) it.copy(alpha = WALLPAPER_CONTAINER_ALPHA) else it }

/** 正在播放那一行的歌名和标签颜色。壁纸哪里深哪里浅算不出来，有壁纸时用正文色 [content]，只靠底色区分 */
@Composable
internal fun playingRowTitleColor(accent: Color, content: Color): Color =
    if (LocalHasCustomBackground.current) content else playingRowAccentColor(accent)

/** 那一行里的跳动条，没有壁纸时和歌名同色 */
@Composable
internal fun playingRowAccentColor(accent: Color): Color = rememberPlayingRowColors(accent).accent

/**
 * [accent] 要给封面取色或主题变色的终点，过渡在这里做。
 * 拿渐变中间的颜色来算，经过黄绿色时色相会突然换边，经过中灰时又找不到看得清的文字颜色
 */
@Composable
private fun rememberPlayingRowColors(accent: Color): PlayingRowColors {
    val background = LocalNeriTargetColorScheme.current.background
    val target = remember(accent, background) { playingRowColors(accent, background) }
    val spec = tween<Color>(PLAYING_ROW_FADE_MILLIS, easing = NeriMotion.SmoothInOut)
    val container by animateColorAsState(target.container, spec, label = "playing-row-container")
    val content by animateColorAsState(target.accent, spec, label = "playing-row-accent")
    return PlayingRowColors(container, content)
}

/**
 * 只取 [accent] 的色相，深浅按页面底色重新定：底色比页面略深一点（深色主题是略亮一点），强调色和底色拉开到看得清。
 * 直接把强调色调淡盖上去，会和页面的灰混成一块脏色
 */
internal fun playingRowColors(accent: Color, background: Color): PlayingRowColors {
    val source = Hct.fromInt(accent.toArgb())
    val page = Hct.fromInt(background.toArgb()).tone
    val dark = page < 50.0
    val container = if (dark) (page + 9.0).coerceAtLeast(13.0) else (page - 4.0).coerceAtMost(94.0)
    val text = if (dark) (container + READABLE_TONE_GAP).coerceAtLeast(82.0) else (container - READABLE_TONE_GAP).coerceAtMost(38.0)
    fun tint(maxChroma: Double, tone: Double) =
        Color(Hct.from(cleanHue(source.hue), source.chroma.coerceAtMost(maxChroma), tone).toInt())
    return PlayingRowColors(container = tint(CONTAINER_CHROMA, container), accent = tint(ACCENT_CHROMA, text))
}

/** 黄和黄绿做成深色字会变成橄榄绿，看着发脏，偏黄的挪到琥珀色，偏绿的挪到绿色 */
private fun cleanHue(hue: Double): Double = when {
    hue <= AMBER_HUE || hue >= GREEN_HUE -> hue
    hue < YELLOW_GREEN_HUE -> AMBER_HUE
    else -> GREEN_HUE
}

private const val AMBER_HUE = 75.0
private const val YELLOW_GREEN_HUE = 118.0
private const val GREEN_HUE = 145.0

private data class PlayingRowHighlightElement(
    val current: Boolean,
    val container: Color,
    val inset: Dp,
    val shape: Shape
) : ModifierNodeElement<PlayingRowHighlightNode>() {
    override fun create() = PlayingRowHighlightNode(this)

    override fun update(node: PlayingRowHighlightNode) = node.update(this)

    override fun InspectorInfo.inspectableProperties() {
        name = "playingRowHighlight"
        properties["current"] = current
    }
}

private class PlayingRowHighlightNode(private var style: PlayingRowHighlightElement) : Modifier.Node(), DrawModifierNode {
    private var strength by mutableFloatStateOf(style.targetStrength)
    private var fade: Job? = null

    /** 这一行还没有以现在这首歌的样子出现过，就没有可以过渡的起点 */
    private var shown = false

    fun update(next: PlayingRowHighlightElement) {
        val changed = next.current != style.current
        // 不在播放的行没有颜色，淡出时接着用刚才的
        style = if (next.current) next else next.copy(container = style.container)
        if (!changed) return
        fade?.cancel()
        if (shown) fade = coroutineScope.launch { fadeTo(next.targetStrength) } else strength = next.targetStrength
    }

    private suspend fun fadeTo(target: Float) =
        animate(strength, target, animationSpec = tween(PLAYING_ROW_FADE_MILLIS, easing = NeriMotion.SmoothInOut)) { value, _ ->
            strength = value
        }

    /** 列表会把滚出屏幕的行拿给别的歌用，上一首的高亮不能跟过去 */
    override fun onReset() = settle()

    override fun onDetach() = settle()

    private fun settle() {
        fade?.cancel()
        shown = false
        strength = style.targetStrength
    }

    override fun ContentDrawScope.draw() {
        shown = true
        if (strength > 0f) drawHighlight(style, strength)
        drawContent()
    }
}

private val PlayingRowHighlightElement.targetStrength: Float get() = if (current) 1f else 0f

private fun DrawScope.drawHighlight(style: PlayingRowHighlightElement, strength: Float) {
    val horizontal = style.inset.toPx()
    val vertical = PlayingRowVerticalInset.toPx()
    if (size.width <= horizontal * 2 || size.height <= vertical * 2) return
    inset(horizontal, vertical) {
        drawOutline(style.shape.createOutline(size, layoutDirection, this), style.container, alpha = strength)
    }
}
