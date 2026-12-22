package moe.ouom.neriplayer.ui.component.lyrics.card

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Drawable
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import coil.Coil
import coil.request.SuccessResult
import kotlin.math.max
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.appicon.AppIconArtwork
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

private const val ArtSizePx = 1200
private const val BrandIconSizePx = 128
private const val BlurSourcePx = 180
private const val MaxBlurRadius = 11
private const val BlurPasses = 3
private const val BrightnessSamplePx = 12

/** 一张歌词图片用到的位图：封面或自选图片，以及软件图标。同一首歌反复换样式时共用。 */
internal class LyricCardAssets(val art: Bitmap?, val brandIcon: Bitmap?) {
    val seed: Int by lazy { art?.let(::lyricCardSeedColor) ?: DefaultCardSeed }

    /** 整张图片看上去有多亮，0 是全黑，1 是全白。 */
    val brightness: Float by lazy {
        val small = art?.scale(BrightnessSamplePx, BrightnessSamplePx) ?: return@lazy 0f
        val pixels = IntArray(BrightnessSamplePx * BrightnessSamplePx)
        small.getPixels(pixels, 0, BrightnessSamplePx, 0, 0, BrightnessSamplePx, BrightnessSamplePx)
        pixels.map { it.brightness }.average().toFloat()
    }
    private var blurred: Pair<Int, Bitmap>? = null

    /** [percent] 为 0 时是原图。模糊图只有百来像素宽，放大后正好柔和。 */
    @Synchronized
    fun backdrop(percent: Int): Bitmap? {
        val source = art ?: return null
        if (percent <= 0) return source
        blurred?.takeIf { it.first == percent }?.let { return it.second }
        val ratio = BlurSourcePx.toFloat() / max(source.width, source.height)
        val small = source.scale(
            (source.width * ratio).roundToInt().coerceAtLeast(1),
            (source.height * ratio).roundToInt().coerceAtLeast(1)
        ).copy(Bitmap.Config.ARGB_8888, true)
        val radius = (MaxBlurRadius * percent / 100f).roundToInt().coerceAtLeast(1)
        repeat(BlurPasses) { small.boxBlurOnce(radius) }
        blurred = percent to small
        return small
    }
}

/** [picture] 是封面地址或自选图片的 Uri；取不到时版式会画自己的底色。 */
internal suspend fun loadLyricCardAssets(context: Context, picture: Any?): LyricCardAssets {
    val art = picture?.let { source ->
        val request = offlineCachedImageRequest(context, source, sizePx = ArtSizePx, allowHardware = false)
        (Coil.imageLoader(context).execute(request) as? SuccessResult)?.drawable?.let(::ownedArtwork)
    }
    return LyricCardAssets(art, AppIconArtwork.maskedBitmap(context, BrandIconSizePx))
}

private fun ownedArtwork(drawable: Drawable): Bitmap {
    val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: ArtSizePx
    val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: ArtSizePx
    val shrink = (ArtSizePx.toFloat() / max(width, height)).coerceAtMost(1f)
    return copyDrawableToOwnedBitmap(
        drawable,
        (width * shrink).roundToInt().coerceAtLeast(1),
        (height * shrink).roundToInt().coerceAtLeast(1),
        Bitmap.Config.ARGB_8888
    )
}

// Coil may return a cache-owned bitmap, so the share card must keep its own copy
internal fun copyDrawableToOwnedBitmap(
    drawable: Drawable,
    width: Int,
    height: Int,
    config: Bitmap.Config
): Bitmap {
    val bitmap = createBitmap(width, height, config)
    val originalBounds = Rect(drawable.bounds)
    return try {
        drawable.setBounds(0, 0, width, height)
        drawable.draw(Canvas(bitmap))
        bitmap
    } catch (error: Throwable) {
        bitmap.recycle()
        throw error
    } finally {
        drawable.bounds = originalBounds
    }
}

internal fun Bitmap.boxBlurOnce(radius: Int) {
    val bitmapWidth = width
    val bitmapHeight = height
    val pixels = IntArray(bitmapWidth * bitmapHeight)
    val temp = IntArray(bitmapWidth * bitmapHeight)
    getPixels(pixels, 0, bitmapWidth, 0, 0, bitmapWidth, bitmapHeight)
    boxBlurPass(pixels, temp, bitmapWidth, bitmapHeight, radius, horizontal = true)
    boxBlurPass(temp, pixels, bitmapWidth, bitmapHeight, radius, horizontal = false)
    setPixels(pixels, 0, bitmapWidth, 0, 0, bitmapWidth, bitmapHeight)
}

private fun boxBlurPass(
    source: IntArray,
    target: IntArray,
    bitmapWidth: Int,
    bitmapHeight: Int,
    radius: Int,
    horizontal: Boolean
) {
    for (y in 0 until bitmapHeight) {
        for (x in 0 until bitmapWidth) {
            var alpha = 0
            var red = 0
            var green = 0
            var blue = 0
            var count = 0
            for (offset in -radius..radius) {
                val sampleIndex = if (horizontal) {
                    y * bitmapWidth + (x + offset).coerceIn(0, bitmapWidth - 1)
                } else {
                    (y + offset).coerceIn(0, bitmapHeight - 1) * bitmapWidth + x
                }
                val color = source[sampleIndex]
                alpha += Color.alpha(color)
                red += Color.red(color)
                green += Color.green(color)
                blue += Color.blue(color)
                count += 1
            }
            target[y * bitmapWidth + x] = Color.argb(alpha / count, red / count, green / count, blue / count)
        }
    }
}
