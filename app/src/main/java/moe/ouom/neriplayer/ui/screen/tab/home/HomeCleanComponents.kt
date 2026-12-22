package moe.ouom.neriplayer.ui.screen.tab.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.palette.graphics.Palette
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Size as CoilSize
import coil.transform.Transformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.theme.rememberCleanPressProgress
import moe.ouom.neriplayer.util.media.isRemoteImageSource
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import kotlin.math.max
import kotlin.math.roundToInt


private val SleeveSize = 40.dp
private val RecordReveal = 14.dp
private val RecordPadding = 7.dp
private val RecordTextGap = 7.dp
internal val HomeRecordInset = SleeveSize + RecordReveal + RecordPadding * 2 + RecordTextGap

@Composable
internal fun homeRecordShape() = neriRoundedShape(if (NeriDesign.isClean) 12.dp else 20.dp)

@Composable
internal fun HomeRecordCard(
    coverUrl: String?,
    offlineMode: Boolean,
    interactions: InteractionSource,
    details: @Composable RowScope.() -> Unit
) {
    val context = LocalContext.current
    val pixels = with(LocalDensity.current) { SleeveSize.roundToPx() }
    val request = remember(context, coverUrl, pixels, offlineMode) {
        offlineCachedImageRequest(context, coverUrl, pixels, allowHardware = false, offlineMode = offlineMode)
    }
    val painter = rememberAsyncImagePainter(request, contentScale = ContentScale.Crop)
    val drawable = (painter.state as? AsyncImagePainter.State.Success)?.result?.drawable
    val colors = MaterialTheme.colorScheme
    val tint = rememberSleeveTint((drawable as? BitmapDrawable)?.bitmap, colors.primary)
    val base = if (NeriDesign.isClean) colors.surfaceContainerLow else colors.secondaryContainer
    val paper = base.copy(
        alpha = if (LocalHasCustomBackground.current) HomeOverImageCardAlpha else 1f
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .drawWithCache {
                // 取色渐变只在绘制时读取，封面陆续加载时卡片不用跟着逐帧重组
                val color = tint.value
                val wash = Brush.horizontalGradient(listOf(lerp(paper, color, 0.32f), lerp(paper, color, 0.05f)))
                onDrawBehind { drawRect(wash) }
            }
            .border(Dp.Hairline, colors.onSurface.copy(alpha = 0.10f), homeRecordShape())
            .padding(horizontal = RecordPadding, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(RecordTextGap),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RecordSleeve(painter, tint, interactions)
        details()
    }
}

@Composable
private fun rememberSleeveTint(bitmap: Bitmap?, fallback: Color): State<Color> {
    // 复用小封面的解码结果，取色不再发起第二次请求
    val sampled by produceState<Color?>(null, bitmap) {
        value = bitmap?.takeUnless { it.isRecycled || it.config == Bitmap.Config.HARDWARE }?.let {
            withContext(Dispatchers.Default) {
                val palette = Palette.from(it).resizeBitmapArea(1024).maximumColorCount(8).generate()
                (palette.vibrantSwatch ?: palette.dominantSwatch)?.rgb?.let { rgb -> Color(rgb) }
            }
        }
    }
    return animateColorAsState(sampled ?: fallback, tween(180), label = "sleeve_tint")
}

@Composable
private fun RecordSleeve(painter: AsyncImagePainter, tint: State<Color>, interactions: InteractionSource) {
    val press = rememberCleanPressProgress(interactions)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    val shape = neriRoundedShape(4.dp)
    Box(Modifier.size(SleeveSize + RecordReveal, SleeveSize)) {
        Spacer(
            Modifier.align(Alignment.CenterEnd).size(SleeveSize - 2.dp)
                .graphicsLayer {
                    translationX = direction * 3.dp.toPx() * press.value
                    rotationZ = direction * 24f * press.value
                }
                .vinylDisc(tint)
        )
        Box(
            modifier = Modifier
                .size(SleeveSize)
                .graphicsLayer {
                    rotationZ = direction * (-4f + 4f * press.value)
                    shadowElevation = 2.dp.toPx()
                    this.shape = shape
                    clip = true
                }
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .border(Dp.Hairline, Color.White.copy(alpha = 0.28f), shape),
            contentAlignment = Alignment.Center
        ) {
            if (painter.state !is AsyncImagePainter.State.Success) {
                Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Image(painter, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        }
    }
}

private fun Modifier.vinylDisc(label: State<Color>): Modifier = drawWithCache {
    val rim = size.minDimension / 2
    val charcoal = Color(0xFF18181D)
    val reflection = Color(0xFF686873)
    val vinyl = Brush.sweepGradient(
        0f to charcoal, 0.08f to reflection, 0.16f to charcoal, 0.35f to Color.Black,
        0.58f to reflection, 0.66f to charcoal, 0.79f to Color.Black, 0.93f to reflection, 1f to charcoal
    )
    val groove = Stroke(width = 0.4.dp.toPx())
    onDrawBehind {
        drawCircle(vinyl)
        drawCircle(Color.White.copy(alpha = 0.38f), rim - groove.width / 2, style = groove)
        repeat(5) { drawCircle(Color.Black.copy(alpha = 0.48f), rim * (0.89f - it * 0.09f), style = groove) }
        drawCircle(lerp(label.value, Color.White, 0.25f), rim * 0.46f)
    }
}

private val FeaturedLabelHeight = 54.dp
private const val FeaturedLabelScrimAlpha = 0.32f
internal const val HomeFeaturedBackdropMaxSizePx = 64
internal const val HomeFeaturedBackdropBlurRadiusPx = 5
private const val HomeFeaturedBackdropBlurPasses = 3

/**
 * Builds a low-resolution, statically pre-blurred Coil request for the featured card label band.
 * Keeps the default disk cache key so it reuses the main cover's downloaded bytes while storing
 * its tiny blurred bitmap under a separate memory cache key via [HomeFeaturedBackdropBlurTransformation].
 */
internal fun homeFeaturedLabelBackdropRequest(
    context: Context,
    data: Any?,
    offlineMode: Boolean
): ImageRequest {
    val remoteSource = isRemoteImageSource(data)
    return ImageRequest.Builder(context)
        .data(data)
        .size(HomeFeaturedBackdropMaxSizePx)
        .precision(Precision.INEXACT)
        .allowHardware(false)
        .bitmapConfig(Bitmap.Config.ARGB_8888)
        .diskCachePolicy(CachePolicy.ENABLED)
        .memoryCachePolicy(CachePolicy.ENABLED)
        .networkCachePolicy(if (offlineMode && remoteSource) CachePolicy.DISABLED else CachePolicy.ENABLED)
        .transformations(HomeFeaturedBackdropBlurTransformation)
        .crossfade(false)
        .build()
}

internal object HomeFeaturedBackdropBlurTransformation : Transformation {
    override val cacheKey: String =
        "home_featured_backdrop_blur:s=$HomeFeaturedBackdropMaxSizePx:" +
            "r=$HomeFeaturedBackdropBlurRadiusPx:p=$HomeFeaturedBackdropBlurPasses"

    override suspend fun transform(input: Bitmap, size: CoilSize): Bitmap {
        val scaled = scaleForFeaturedBackdropBlur(input, HomeFeaturedBackdropMaxSizePx)
        val readable = if (scaled.config == Bitmap.Config.ARGB_8888) {
            scaled
        } else {
            scaled.copy(Bitmap.Config.ARGB_8888, false) ?: return scaled
        }
        val width = readable.width
        val height = readable.height
        val pixels = IntArray(width * height)
        readable.getPixels(pixels, 0, width, 0, 0, width, height)
        if (readable !== scaled) readable.recycle()
        if (scaled !== input) scaled.recycle()

        applySeparableBoxBlur(
            pixels = pixels,
            width = width,
            height = height,
            radius = HomeFeaturedBackdropBlurRadiusPx,
            passes = HomeFeaturedBackdropBlurPasses
        )
        return createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }
}

private fun scaleForFeaturedBackdropBlur(source: Bitmap, maxDimensionPx: Int): Bitmap {
    val longestEdge = max(source.width, source.height)
    if (longestEdge <= maxDimensionPx) return source
    val scale = maxDimensionPx.toFloat() / longestEdge.toFloat()
    val targetWidth = (source.width * scale).roundToInt().coerceAtLeast(1)
    val targetHeight = (source.height * scale).roundToInt().coerceAtLeast(1)
    return source.scale(targetWidth, targetHeight, filter = true)
}

internal fun applySeparableBoxBlur(
    pixels: IntArray,
    width: Int,
    height: Int,
    radius: Int,
    passes: Int
) {
    if (width <= 0 || height <= 0 || radius <= 0 || passes <= 0 || pixels.size < width * height) {
        return
    }
    val scratch = IntArray(pixels.size)
    repeat(passes) {
        boxBlurHorizontal(pixels, scratch, width, height, radius)
        boxBlurVertical(scratch, pixels, width, height, radius)
    }
}

private fun boxBlurHorizontal(
    src: IntArray,
    dst: IntArray,
    width: Int,
    height: Int,
    radius: Int
) {
    val window = radius * 2 + 1
    val lastX = width - 1
    for (y in 0 until height) {
        val rowOffset = y * width
        var sumA = 0
        var sumR = 0
        var sumG = 0
        var sumB = 0
        for (i in -radius..radius) {
            val pixel = src[rowOffset + i.coerceIn(0, lastX)]
            sumA += pixel ushr 24
            sumR += (pixel ushr 16) and 0xFF
            sumG += (pixel ushr 8) and 0xFF
            sumB += pixel and 0xFF
        }
        for (x in 0 until width) {
            dst[rowOffset + x] = packBlurredArgb(sumA / window, sumR / window, sumG / window, sumB / window)
            val addPixel = src[rowOffset + (x + radius + 1).coerceAtMost(lastX)]
            val remPixel = src[rowOffset + (x - radius).coerceAtLeast(0)]
            sumA += (addPixel ushr 24) - (remPixel ushr 24)
            sumR += ((addPixel ushr 16) and 0xFF) - ((remPixel ushr 16) and 0xFF)
            sumG += ((addPixel ushr 8) and 0xFF) - ((remPixel ushr 8) and 0xFF)
            sumB += (addPixel and 0xFF) - (remPixel and 0xFF)
        }
    }
}

private fun boxBlurVertical(
    src: IntArray,
    dst: IntArray,
    width: Int,
    height: Int,
    radius: Int
) {
    val window = radius * 2 + 1
    val lastY = height - 1
    for (x in 0 until width) {
        var sumA = 0
        var sumR = 0
        var sumG = 0
        var sumB = 0
        for (i in -radius..radius) {
            val pixel = src[i.coerceIn(0, lastY) * width + x]
            sumA += pixel ushr 24
            sumR += (pixel ushr 16) and 0xFF
            sumG += (pixel ushr 8) and 0xFF
            sumB += pixel and 0xFF
        }
        for (y in 0 until height) {
            dst[y * width + x] = packBlurredArgb(sumA / window, sumR / window, sumG / window, sumB / window)
            val addPixel = src[(y + radius + 1).coerceAtMost(lastY) * width + x]
            val remPixel = src[(y - radius).coerceAtLeast(0) * width + x]
            sumA += (addPixel ushr 24) - (remPixel ushr 24)
            sumR += ((addPixel ushr 16) and 0xFF) - ((remPixel ushr 16) and 0xFF)
            sumG += ((addPixel ushr 8) and 0xFF) - ((remPixel ushr 8) and 0xFF)
            sumB += (addPixel and 0xFF) - (remPixel and 0xFF)
        }
    }
}

private fun packBlurredArgb(a: Int, r: Int, g: Int, b: Int): Int =
    (a shl 24) or (r shl 16) or (g shl 8) or b

/**
 * Square artwork over a frosted label band backed by a statically pre-blurred low-resolution
 * cached bitmap, avoiding per-card real-time `RenderEffect` blur layers while scrolling.
 */
@Composable
internal fun HomeFeaturedArtwork(
    model: Any?,
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    backdropModel: Any? = null,
    clipToCardShape: Boolean = true
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (clipToCardShape) Modifier.clip(NeriDesign.tokens.cardShape) else Modifier)
            .background(Color(0xFF2A2A2E))
    ) {
        AsyncImage(
            model = model,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = FeaturedLabelHeight)
                .clipToBounds()
        ) {
            if (backdropModel != null) {
                AsyncImage(
                    model = backdropModel,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.BottomCenter,
                    modifier = Modifier.matchParentSize()
                )
            }
            Box(
                Modifier
                    .matchParentSize()
                    .background(Color.Black.copy(alpha = FeaturedLabelScrimAlpha))
            )
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

private val ScrollEdgeFadeHeight = 24.dp
private const val ScrollEdgeFadeMillis = 180

/**
 * iOS-style scroll edge for the clean home: once content slides under the pinned title and
 * search, its top edge fades into the page instead of being cut by the grid bounds. Isolated
 * in a fixed-height overlay composable so `canScrollBackward` toggles never recompose the grid
 * and `LargeTopAppBar` height changes never invalidate the gradient brush cache.
 */
@Composable
internal fun HomeScrollEdgeFadeOverlay(
    gridState: LazyGridState,
    modifier: Modifier = Modifier
) {
    if (!NeriDesign.isClean || LocalHasCustomBackground.current) return
    val scrolled by remember(gridState) { derivedStateOf { gridState.canScrollBackward } }
    val alpha = animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        animationSpec = tween(ScrollEdgeFadeMillis),
        label = "home-scroll-edge"
    )
    val color = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(ScrollEdgeFadeHeight)
            .drawWithCache {
                val fade = Brush.verticalGradient(
                    0f to color,
                    1f to color.copy(alpha = 0f),
                    endY = size.height
                )
                onDrawBehind {
                    val visible = alpha.value
                    if (visible > 0.01f) drawRect(fade, size = size, alpha = visible)
                }
            }
    )
}
