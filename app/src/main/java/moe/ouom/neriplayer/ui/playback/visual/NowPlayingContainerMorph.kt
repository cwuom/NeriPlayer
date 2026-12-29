package moe.ouom.neriplayer.ui.playback.visual

import androidx.compose.ui.graphics.isSpecified
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.animation.CoverFlightFrame
import moe.ouom.neriplayer.ui.animation.turnedCoverScale
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring
import moe.ouom.neriplayer.ui.theme.addSmoothedRoundRect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val MorphOpenDamping = 0.9f
private const val MorphOpenStiffness = 260f
// 再往前收手，整屏大小的卡片会在最后一帧跳几个像素
private const val MorphSettled = 0.9995f
private const val MorphCloseDurationMillis = 250
/** On close the card dissolves into the returning mini player instead of covering it. */
private const val CloseCardFadeSpan = 0.2f
/** On open the card fades in over the capsule so the mini player content cross-fades away. */
private const val OpenCardFadeSpan = 0.14f
/** The card keeps the capsule's own color at first and only takes the page tint as it grows. */
private const val CardColorSpan = 0.5f
private const val MorphScrimAlpha = 0.16f
/** Page content fades in over this slice of the morph; the card and artwork lead. */
private const val ContentFadeStart = 0.06f
private const val ContentFadeEnd = 0.42f
private val MorphCardColor = Color(0xFF19191C)
/** How far a back gesture previews the close morph before the user commits. */
private const val MorphBackPreviewDepth = 0.4f

@Stable
internal class NowPlayingMorphState(initiallyVisible: Boolean) {
    val progress = Animatable(if (initiallyVisible) 1f else 0f)
    var mounted by mutableStateOf(initiallyVisible)
        internal set
    var closing by mutableStateOf(false)
        internal set
}

/**
 * 播放页保留到收起动画结束，过渡中由 [NowPlayingContainerMorph] 接管共享封面
 */
@Composable
internal fun rememberNowPlayingMorphState(
    visible: Boolean,
    flight: SharedCoverFlightState?,
    artwork: () -> ImageBitmap? = { null },
    backProgress: () -> Float = { 0f }
): NowPlayingMorphState {
    val state = remember { NowPlayingMorphState(initiallyVisible = visible) }
    val latestArtwork by rememberUpdatedState(artwork)
    val dragging by remember(flight) {
        derivedStateOf { flight?.dragOpenProgress != null }
    }
    LaunchedEffect(visible, dragging) {
        val linked = flight
        if (dragging && !visible && linked != null) {
            // the finger owns the morph; release hands over to the open or close branch
            state.closing = false
            state.mounted = true
            linked.beginLinked(latestArtwork())
            snapshotFlow { linked.dragOpenProgress }.collect { dragProgress ->
                if (dragProgress != null) state.progress.snapTo(dragProgress.coerceIn(0f, 1f))
            }
        } else if (visible) {
            state.closing = false
            state.mounted = true
            if (state.progress.value < 1f) {
                linked?.beginLinked(latestArtwork())
                // 先让播放器完成首次布局，animateTo 自己还会等待一帧才启动弹簧
                if (state.progress.value <= 0f) withFrameNanos { }
                state.progress.animateTo(1f, spring(MorphOpenDamping, MorphOpenStiffness))
            }
            linked?.endLinked()
            // a back gesture scrubs the close morph; commit continues it, cancel springs back
            snapshotFlow { backProgress().coerceIn(0f, 1f) }.collect { back ->
                if (back > 0f) {
                    linked?.beginLinked(latestArtwork(), followMiniPlayerGeometry = true)
                } else linked?.endLinked()
                state.progress.snapTo(1f - back * MorphBackPreviewDepth)
            }
        } else if (state.mounted) {
            state.closing = true
            linked?.beginLinked(latestArtwork(), followMiniPlayerGeometry = true)
            state.progress.animateTo(0f, tween(MorphCloseDurationMillis, easing = FastOutSlowInEasing))
            state.mounted = false
            linked?.endLinked()
        }
    }
    DisposableEffect(flight) {
        onDispose { flight?.endLinked() }
    }
    return state
}

/**
 * Container transform from the mini player capsule to the full page, after the reference
 * motion: an opaque card grows out of the capsule, the page rides inside it scaled to the
 * card width and top-aligned, and the artwork flies on its own from the mini cover to the
 * page cover's live position so it stays crisp and continuous the whole way.
 */
@Composable
internal fun NowPlayingContainerMorph(
    morph: NowPlayingMorphState,
    flight: SharedCoverFlightState?,
    capsuleInWindow: () -> Rect?,
    cardColor: Color = MorphCardColor,
    content: @Composable () -> Unit
) {
    val progress = morph.progress
    val progressState = remember(progress) { progress.asState() }
    val startColor = { flight?.miniPlayerContainerColor ?: Color.Unspecified }
    DisposableEffect(flight, progressState) {
        val owner = flight
        owner?.nowPlayingMorphProgressState = progressState
        onDispose {
            if (owner != null && owner.nowPlayingMorphProgressState === progressState) {
                owner.nowPlayingMorphProgressState = null
            }
        }
    }
    val density = LocalDensity.current
    val capsuleCornerPx = with(density) { 22.dp.toPx() }
    val cardCornerPx = with(density) { 40.dp.toPx() }
    val geometry = remember { MorphGeometry() }
    val coverPath = remember { Path() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { geometry.origin = it.positionInWindow() }
            // 卡片和飞行封面逐帧更新，单独录制以免连带重绘外层场景
            .graphicsLayer()
            .drawBehind {
                val p = progress.value.coerceIn(0f, 1f)
                if (p >= MorphSettled) return@drawBehind
                val scrim = MorphScrimAlpha * p
                if (scrim > 0f) drawRect(Color.Black.copy(alpha = scrim))
                val card = geometry.card(p, size, capsuleInWindow())
                val corner = morphCorner(p, capsuleCornerPx, cardCornerPx)
                val fadeSpan = if (morph.closing) CloseCardFadeSpan else OpenCardFadeSpan
                val cardAlpha = smoothStep(p / fadeSpan)
                val color = startColor().let { start ->
                    if (start.isSpecified) {
                        androidx.compose.ui.graphics.lerp(start.copy(alpha = 1f), cardColor, smoothStep(p / CardColorSpan))
                    } else {
                        cardColor
                    }
                }
                drawRoundRect(
                    color = color.copy(alpha = cardAlpha),
                    topLeft = card.topLeft,
                    size = card.size,
                    cornerRadius = CornerRadius(corner)
                )
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1f)
                    if (p >= MorphSettled) {
                        geometry.scale = 1f
                        geometry.translation = Offset.Zero
                        return@graphicsLayer
                    }
                    val card = geometry.card(p, size, capsuleInWindow())
                    val scale = if (size.width > 0f) (card.width / size.width).coerceAtLeast(0.01f) else 1f
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = scale
                    scaleY = scale
                    translationX = card.left
                    translationY = card.top
                    alpha = ((p - ContentFadeStart) / (ContentFadeEnd - ContentFadeStart)).coerceIn(0f, 1f)
                    shape = MorphCardShape(
                        bottom = card.height / scale,
                        cornerPx = morphCorner(p, capsuleCornerPx, cardCornerPx) / scale
                    )
                    clip = true
                    geometry.scale = scale
                    geometry.translation = Offset(card.left, card.top)
                }
                .onPlaced { geometry.content = it }
        ) {
            content()
        }
        Canvas(Modifier.fillMaxSize()) {
            if (flight?.linked != true || !flight.hidesCovers) return@Canvas
            val p = progress.value.coerceIn(0f, 1f)
            val bitmap = flight.linkedBitmap ?: return@Canvas
            val from = flight.miniCoverBounds?.translate(-geometry.origin) ?: return@Canvas
            val to = geometry.pageCover(flight) ?: return@Canvas
            val rect = lerp(from, to.bounds, p)
            if (rect.width <= 1f || rect.height <= 1f) return@Canvas
            val corner = lerp(flight.miniCoverCornerPx, to.cornerPx, p)
            val smoothing = lerp(flight.miniCoverCornerSmoothing, to.cornerSmoothing, p)
            coverPath.reset()
            coverPath.addSmoothedRoundRect(rect.width, rect.height, corner, smoothing)
            val turn = to.turn * p
            translate(rect.left, rect.top) {
                clipPath(coverPath) {
                    val center = Offset(rect.width / 2f, rect.height / 2f)
                    val scale = turnedCoverScale(turn, corner, min(rect.width, rect.height))
                    withTransform({
                        rotate(turn, center)
                        scale(scale, scale, center)
                    }) { drawCover(bitmap, rect.size) }
                }
            }
        }
    }
}

private fun DrawScope.drawCover(bitmap: ImageBitmap, into: Size) {
    val (srcOffset, srcSize) = centerCrop(bitmap, into)
    drawImage(
        image = bitmap,
        srcOffset = srcOffset,
        srcSize = srcSize,
        dstOffset = IntOffset.Zero,
        dstSize = IntSize(into.width.roundToInt(), into.height.roundToInt())
    )
}

private const val CornerTaperStart = 0.8f

private fun smoothStep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/** Grows from the capsule radius, then tapers to square so the hand-off to the page is seamless. */
private fun morphCorner(p: Float, capsulePx: Float, cardPx: Float): Float =
    if (p < CornerTaperStart) {
        lerp(capsulePx, cardPx, p / CornerTaperStart)
    } else {
        lerp(cardPx, 0f, (p - CornerTaperStart) / (1f - CornerTaperStart))
    }

/** Card tint from the cover seed, kept dark so white chrome and text read on it immediately. */
internal fun nowPlayingMorphCardColor(seedHex: String?): Color {
    val seed = seedHex?.removePrefix("#")?.toLongOrNull(16) ?: return MorphCardColor
    val hsl = FloatArray(3)
    androidx.core.graphics.ColorUtils.colorToHSL((0xFF000000 or seed).toInt(), hsl)
    hsl[1] = hsl[1].coerceAtMost(0.42f)
    hsl[2] = 0.16f
    return Color(androidx.core.graphics.ColorUtils.HSLToColor(hsl))
}

/** Shared per-frame geometry; plain fields because only draw and layer blocks read them. */
private class MorphGeometry {
    var origin: Offset = Offset.Zero
    var content: LayoutCoordinates? = null
    var scale: Float = 1f
    var translation: Offset = Offset.Zero

    fun card(p: Float, size: Size, capsuleInWindow: Rect?): Rect {
        val capsule = capsuleInWindow?.translate(-origin)
            // a recreated player has no capsule in this viewport, so fade without inventing one
            ?: Rect(Offset.Zero, size)
        return Rect(
            left = lerp(capsule.left, 0f, p),
            top = lerp(capsule.top, 0f, p),
            right = lerp(capsule.right, size.width, p),
            bottom = lerp(capsule.bottom, size.height, p)
        )
    }

    /** Page artwork bounds in this layer's space, following the content scale and translation. */
    fun pageCover(flight: SharedCoverFlightState): CoverFlightFrame? {
        val host = content ?: return null
        if (!host.isAttached) return null
        val frame = flight.targetFrameIn(host) ?: return null
        val local = frame.bounds
        val bounds = Rect(
            left = translation.x + local.left * scale,
            top = translation.y + local.top * scale,
            right = translation.x + local.right * scale,
            bottom = translation.y + local.bottom * scale
        )
        return frame.copy(bounds = bounds, cornerPx = frame.cornerPx * scale)
    }
}

internal class MorphCardShape(
    private val bottom: Float,
    private val cornerPx: Float
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val rect = Rect(0f, 0f, size.width, bottom.coerceIn(1f, size.height.coerceAtLeast(1f)))
        val corner = cornerPx.coerceAtMost(minOf(rect.width, rect.height) / 2f)
        return Outline.Rounded(RoundRect(rect, CornerRadius(corner)))
    }
}

private fun centerCrop(bitmap: ImageBitmap, dst: Size): Pair<IntOffset, IntSize> {
    val scale = max(dst.width / bitmap.width, dst.height / bitmap.height)
    val srcWidth = (dst.width / scale).roundToInt().coerceIn(1, bitmap.width)
    val srcHeight = (dst.height / scale).roundToInt().coerceIn(1, bitmap.height)
    return IntOffset((bitmap.width - srcWidth) / 2, (bitmap.height - srcHeight) / 2) to IntSize(srcWidth, srcHeight)
}

private fun lerp(start: Rect, stop: Rect, fraction: Float): Rect = Rect(
    left = lerp(start.left, stop.left, fraction),
    top = lerp(start.top, stop.top, fraction),
    right = lerp(start.right, stop.right, fraction),
    bottom = lerp(start.bottom, stop.bottom, fraction)
)

private fun lerp(start: Float, stop: Float, fraction: Float): Float = start + (stop - start) * fraction
