package moe.ouom.neriplayer.ui.component.lyrics

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.core.graphics.scale
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import coil.Coil
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.util.media.buildRemoteSongShareUrl
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import java.io.File
import kotlin.math.roundToInt
import android.graphics.Color as AndroidColor
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable

private const val LyricShareCardSizePx = 1080
private const val LyricShareCardCacheDir = "lyric_share_cards"
private const val LyricShareCardBrand = "NeriPlayer"
private const val LyricShareCardCacheMaxFiles = 8
private const val LyricShareCardCacheMinAgeMs = 5 * 60 * 1000L
private const val LyricShareCardPreferredTextSizePx = 66f
private const val LyricShareCardMinimumTextSizePx = 44f
private const val LyricShareCardTextSizeStepPx = 4f

internal suspend fun createAndShareLyricCard(
    context: Context,
    song: SongItem,
    coverUrl: String?,
    lyrics: List<LyricEntry>,
    queue: List<SongItem>
) {
    val appContext = context.applicationContext
    val file = withContext(Dispatchers.IO) {
        var coverBitmap: Bitmap? = null
        var appIconBitmap: Bitmap? = null
        try {
            coverBitmap = loadCoverBitmap(appContext, coverUrl)
            appIconBitmap = loadAppIconBitmap(appContext)
            val bitmap = drawLyricShareCard(
                song = song,
                lyricsText = lyrics.joinToString(separator = "\n") { it.text },
                coverBitmap = coverBitmap,
                appIconBitmap = appIconBitmap
            )
            try {
                saveLyricShareCard(appContext, bitmap, song)
            } finally {
                recycleBitmap(bitmap)
            }
        } finally {
            recycleBitmap(coverBitmap)
            recycleBitmap(appIconBitmap)
        }
    }
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file
    )
    val shareText = buildLyricCardShareText(song, queue)
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TEXT, shareText)
        putExtra(Intent.EXTRA_TITLE, song.displayName())
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newUri(context.contentResolver, file.name, uri)
    }
    context.startActivityOrShowUnavailable(Intent.createChooser(sendIntent, null))
}

private suspend fun loadCoverBitmap(context: Context, coverUrl: String?): Bitmap? {
    if (coverUrl.isNullOrBlank()) return null
    return runCatching {
        val request = offlineCachedImageRequest(
            context = context,
            data = coverUrl,
            sizePx = 512,
            allowHardware = false
        )
        val result = Coil.imageLoader(context).execute(request)
        (result as? SuccessResult)?.drawable?.let { drawable ->
            copyDrawableToOwnedBitmap(
                drawable = drawable,
                width = 512,
                height = 512,
                config = Bitmap.Config.ARGB_8888
            )
        }
    }.getOrNull()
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

private fun loadAppIconBitmap(context: Context): Bitmap? {
    return runCatching {
        copyDrawableToOwnedBitmap(
            drawable = context.packageManager.getApplicationIcon(context.applicationInfo),
            width = 128,
            height = 128,
            config = Bitmap.Config.ARGB_8888
        )
    }.getOrNull()
}

private fun drawLyricShareCard(
    song: SongItem,
    lyricsText: String,
    coverBitmap: Bitmap?,
    appIconBitmap: Bitmap?
): Bitmap {
    val size = LyricShareCardSizePx
    val width = size.toFloat()
    val height = size.toFloat()
    val padding = 88f
    val bottomBarHeight = 214f
    val bottomBarTop = height - bottomBarHeight
    val lyricsTop = 246f
    val lyricsMaxHeight = (bottomBarTop - lyricsTop - 48f).roundToInt()
    val lyricsLayout = buildLyricCardLayout(
        text = lyricsText,
        width = (width - padding * 2).roundToInt(),
        maxHeight = lyricsMaxHeight
    )

    val bitmap = createBitmap(size, size)
    return try {
        val canvas = Canvas(bitmap)
        val cardRect = RectF(0f, 0f, width, height)
        val cardPath = Path().apply {
            addRoundRect(cardRect, 76f, 76f, Path.Direction.CW)
        }

        canvas.withClip(cardPath) {
            drawLyricCardBackground(this, cardRect, coverBitmap)
            drawLyricCardBrand(this, padding, appIconBitmap)
            withTranslation(padding, lyricsTop) {
                lyricsLayout.draw(this)
            }
            drawBlurredBottomBackdrop(
                canvas = this,
                sourceBitmap = bitmap,
                top = bottomBarTop,
                height = bottomBarHeight
            )
            drawSongInfoBar(
                canvas = this,
                song = song,
                coverBitmap = coverBitmap,
                top = bottomBarTop,
                height = bottomBarHeight,
                padding = padding
            )
        }
        bitmap
    } catch (error: Throwable) {
        recycleBitmap(bitmap)
        throw error
    }
}

private fun buildLyricCardLayout(
    text: String,
    width: Int,
    maxHeight: Int
): StaticLayout {
    var textSize = LyricShareCardPreferredTextSizePx
    var truncatedLayout: StaticLayout? = null
    while (textSize >= LyricShareCardMinimumTextSizePx) {
        val lineSpacingExtra = lyricShareCardLineSpacing(textSize)
        val layout = buildLyricCardLayoutWithinHeight(
            text = text,
            paint = lyricShareCardTextPaint(textSize),
            width = width,
            maxHeight = maxHeight,
            lineSpacingExtra = lineSpacingExtra
        )
        if (!layout.isEllipsized()) return layout
        truncatedLayout = layout
        textSize -= LyricShareCardTextSizeStepPx
    }
    return checkNotNull(truncatedLayout)
}

private fun lyricShareCardTextPaint(textSize: Float): TextPaint {
    return TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        this.textSize = textSize
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
}

private fun lyricShareCardLineSpacing(textSize: Float): Float {
    return if (textSize > LyricShareCardMinimumTextSizePx) 16f else 12f
}

private fun buildLyricCardLayoutWithinHeight(
    text: String,
    paint: TextPaint,
    width: Int,
    maxHeight: Int,
    lineSpacingExtra: Float
): StaticLayout {
    var maxLines = lyricShareCardMaxLinesForHeight(
        maxHeight = maxHeight,
        lineHeight = paint.fontMetrics.descent - paint.fontMetrics.ascent,
        lineSpacingExtra = lineSpacingExtra
    )
    while (maxLines > 1) {
        val layout = buildStaticLayout(
            text = text,
            paint = paint,
            width = width,
            maxLines = maxLines,
            lineSpacingExtra = lineSpacingExtra
        )
        if (layout.height <= maxHeight) return layout
        maxLines -= 1
    }
    return buildStaticLayout(
        text = text,
        paint = paint,
        width = width,
        maxLines = 1,
        lineSpacingExtra = lineSpacingExtra
    )
}

internal fun lyricShareCardMaxLinesForHeight(
    maxHeight: Int,
    lineHeight: Float,
    lineSpacingExtra: Float
): Int {
    require(maxHeight > 0) { "Maximum lyric card height must be positive" }
    require(lineHeight > 0f) { "Lyric card line height must be positive" }
    require(lineSpacingExtra >= 0f) { "Lyric card line spacing must not be negative" }
    return ((maxHeight + lineSpacingExtra) / (lineHeight + lineSpacingExtra))
        .toInt()
        .coerceAtLeast(1)
}

private fun StaticLayout.isEllipsized(): Boolean {
    return lineCount > 0 && getEllipsisCount(lineCount - 1) > 0
}

private fun buildStaticLayout(
    text: String,
    paint: TextPaint,
    width: Int,
    maxLines: Int,
    lineSpacingExtra: Float
): StaticLayout {
    return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setEllipsize(TextUtils.TruncateAt.END)
        .setMaxLines(maxLines)
        .setLineSpacing(lineSpacingExtra, 1f)
        .setIncludePad(false)
        .build()
}

private fun drawLyricCardBackground(
    canvas: Canvas,
    rect: RectF,
    coverBitmap: Bitmap?
) {
    val seedColor = coverBitmap?.averageColor() ?: AndroidColor.rgb(156, 148, 80)
    if (coverBitmap != null) {
        val blurredCover = buildBlurredCardBackground(coverBitmap, rect.width().roundToInt())
        try {
            canvas.drawBitmap(blurredCover, null, rect, Paint(Paint.ANTI_ALIAS_FLAG))
        } finally {
            recycleBitmap(blurredCover)
        }
    } else {
        val startColor = blendColor(seedColor, AndroidColor.WHITE, 0.18f)
        val endColor = blendColor(seedColor, AndroidColor.BLACK, 0.28f)
        val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                rect.left,
                rect.top,
                rect.right,
                rect.bottom,
                intArrayOf(startColor, seedColor, endColor),
                floatArrayOf(0f, 0.62f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(rect, backgroundPaint)
    }

    canvas.drawRect(
        rect,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                rect.left,
                rect.top,
                rect.right,
                rect.bottom,
                intArrayOf(
                    AndroidColor.argb(86, 255, 255, 255),
                    AndroidColor.argb(64, 0, 0, 0),
                    AndroidColor.argb(118, 0, 0, 0)
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    )
}

private fun drawLyricCardBrand(
    canvas: Canvas,
    padding: Float,
    appIconBitmap: Bitmap?
) {
    val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(142, 255, 255, 255)
        textSize = 42f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val iconSize = 48f
    val iconTop = 84f
    if (appIconBitmap != null) {
        drawRoundedBitmap(
            canvas = canvas,
            bitmap = appIconBitmap,
            rect = RectF(padding, iconTop, padding + iconSize, iconTop + iconSize),
            cornerRadius = 12f,
            alpha = 150
        )
    } else {
        val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.argb(142, 255, 255, 255)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(padding + 12f, 108f, 16f, iconPaint)
        canvas.drawCircle(padding + 38f, 92f, 9f, iconPaint)
        canvas.drawCircle(padding + 38f, 124f, 9f, iconPaint)
    }
    canvas.drawText(LyricShareCardBrand, padding + iconSize + 18f, 124f, brandPaint)
}

private fun drawBlurredBottomBackdrop(
    canvas: Canvas,
    sourceBitmap: Bitmap,
    top: Float,
    height: Float
) {
    val sourceTop = top.roundToInt().coerceIn(0, sourceBitmap.height - 1)
    val sourceHeight = height.roundToInt().coerceIn(1, sourceBitmap.height - sourceTop)
    val source = Bitmap.createBitmap(
        sourceBitmap,
        0,
        sourceTop,
        sourceBitmap.width,
        sourceHeight
    )
    var small: Bitmap? = null
    var blurred: Bitmap? = null
    var glass: Bitmap? = null
    try {
        val smallWidth = (source.width / 8).coerceAtLeast(1)
        val smallHeight = (source.height / 8).coerceAtLeast(1)
        val smallBitmap = source.scale(smallWidth, smallHeight)
        small = smallBitmap
        val blurredBitmap = smallBitmap.boxBlur(radius = 6, iterations = 2)
        blurred = blurredBitmap
        glass = blurredBitmap.scale(source.width, source.height)
        val target = RectF(0f, top, sourceBitmap.width.toFloat(), top + height)
        canvas.drawBitmap(glass, null, target, Paint(Paint.ANTI_ALIAS_FLAG))
    } finally {
        recycleBitmap(glass)
        recycleBitmap(blurred)
        recycleBitmap(small)
        recycleBitmap(source)
    }
}

private fun buildBlurredCardBackground(
    coverBitmap: Bitmap,
    targetSize: Int
): Bitmap {
    val smallSize = (targetSize / 8).coerceAtLeast(1)
    var small: Bitmap? = null
    var blurred: Bitmap? = null
    try {
        val smallBitmap = coverBitmap.scale(smallSize, smallSize)
        small = smallBitmap
        val blurredBitmap = smallBitmap.boxBlur(radius = 7, iterations = 3)
        blurred = blurredBitmap
        return blurredBitmap.scale(targetSize, targetSize)
    } finally {
        recycleBitmap(blurred)
        recycleBitmap(small)
    }
}

private fun drawSongInfoBar(
    canvas: Canvas,
    song: SongItem,
    coverBitmap: Bitmap?,
    top: Float,
    height: Float,
    padding: Float
) {
    canvas.drawRect(
        0f,
        top,
        LyricShareCardSizePx.toFloat(),
        top + height,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.argb(70, 255, 255, 255)
        }
    )

    val coverSize = 132f
    val coverTop = top + (height - coverSize) / 2f
    drawCover(canvas, coverBitmap, padding, coverTop, coverSize, song.displayName())

    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        textSize = 46f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(224, 255, 255, 255)
        textSize = 38f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    val textLeft = padding + coverSize + 28f
    val textWidth = LyricShareCardSizePx - textLeft - padding
    drawSingleLine(canvas, song.displayName(), textLeft, top + 82f, textWidth, titlePaint)
    drawSingleLine(canvas, song.displayArtist(), textLeft, top + 136f, textWidth, artistPaint)
}

private fun drawRoundedBitmap(
    canvas: Canvas,
    bitmap: Bitmap,
    rect: RectF,
    cornerRadius: Float,
    alpha: Int = 255
) {
    val path = Path().apply {
        addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.alpha = alpha.coerceIn(0, 255)
    }
    canvas.withClip(path) {
        drawBitmap(bitmap, null, rect, paint)
    }
}

private fun drawCover(
    canvas: Canvas,
    coverBitmap: Bitmap?,
    left: Float,
    top: Float,
    size: Float,
    fallbackText: String
) {
    val rect = RectF(left, top, left + size, top + size)
    if (coverBitmap != null) {
        val path = Path().apply {
            addRoundRect(rect, 28f, 28f, Path.Direction.CW)
        }
        canvas.withClip(path) {
            drawBitmap(coverBitmap, null, rect, Paint(Paint.ANTI_ALIAS_FLAG))
        }
        return
    }

    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            left,
            top,
            left + size,
            top + size,
            AndroidColor.rgb(229, 88, 112),
            AndroidColor.rgb(90, 138, 168),
            Shader.TileMode.CLAMP
        )
    }
    canvas.drawRoundRect(rect, 28f, 28f, paint)
    val letter = fallbackText.trim().firstOrNull()?.toString().orEmpty()
    if (letter.isNotBlank()) {
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            textSize = 58f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val baseline = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(letter, rect.centerX(), baseline, textPaint)
    }
}

private fun Bitmap.averageColor(): Int {
    val stepX = (width / 48).coerceAtLeast(1)
    val stepY = (height / 48).coerceAtLeast(1)
    var red = 0L
    var green = 0L
    var blue = 0L
    var count = 0L
    var y = 0
    while (y < height) {
        var x = 0
        while (x < width) {
            val color = this[x, y]
            val alpha = AndroidColor.alpha(color)
            if (alpha > 24) {
                red += AndroidColor.red(color)
                green += AndroidColor.green(color)
                blue += AndroidColor.blue(color)
                count += 1
            }
            x += stepX
        }
        y += stepY
    }
    if (count == 0L) return AndroidColor.rgb(156, 148, 80)
    return AndroidColor.rgb(
        (red / count).toInt(),
        (green / count).toInt(),
        (blue / count).toInt()
    )
}

private fun blendColor(
    from: Int,
    to: Int,
    ratio: Float
): Int {
    val safeRatio = ratio.coerceIn(0f, 1f)
    val inverse = 1f - safeRatio
    return AndroidColor.rgb(
        (AndroidColor.red(from) * inverse + AndroidColor.red(to) * safeRatio).roundToInt(),
        (AndroidColor.green(from) * inverse + AndroidColor.green(to) * safeRatio).roundToInt(),
        (AndroidColor.blue(from) * inverse + AndroidColor.blue(to) * safeRatio).roundToInt()
    )
}

private fun Bitmap.boxBlur(
    radius: Int,
    iterations: Int
): Bitmap {
    val working = copy(Bitmap.Config.ARGB_8888, true)
    repeat(iterations.coerceAtLeast(1)) {
        working.boxBlurOnce(radius.coerceAtLeast(1))
    }
    return working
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
                alpha += AndroidColor.alpha(color)
                red += AndroidColor.red(color)
                green += AndroidColor.green(color)
                blue += AndroidColor.blue(color)
                count += 1
            }
            target[y * bitmapWidth + x] = AndroidColor.argb(
                alpha / count,
                red / count,
                green / count,
                blue / count
            )
        }
    }
}

private fun buildLyricCardShareText(
    song: SongItem,
    queue: List<SongItem>
): String {
    val titleLine = "${song.displayName()} - ${song.displayArtist()}"
    if (song.isLocalSong()) return titleLine
    val shareUrl = buildRemoteSongShareUrl(song, queue)
    return if (shareUrl.isNullOrBlank()) titleLine else "$titleLine\n$shareUrl"
}

private fun drawSingleLine(
    canvas: Canvas,
    text: String,
    x: Float,
    baseline: Float,
    maxWidth: Float,
    paint: TextPaint
) {
    val ellipsized = TextUtils.ellipsize(
        text,
        paint,
        maxWidth,
        TextUtils.TruncateAt.END
    ).toString()
    canvas.drawText(ellipsized, x, baseline, paint)
}

private fun saveLyricShareCard(
    context: Context,
    bitmap: Bitmap,
    song: SongItem
): File {
    val dir = File(context.cacheDir, LyricShareCardCacheDir).apply {
        if (!exists()) mkdirs()
    }
    val safeId = "${song.id}-${System.currentTimeMillis()}"
    val file = File(dir, "neriplayer-lyrics-$safeId.png")
    file.outputStream().use { output ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
    }
    lyricShareCardFilesToDelete(
        files = dir.listFiles()?.toList().orEmpty(),
        nowMs = System.currentTimeMillis()
    ).forEach { it.delete() }
    return file
}

internal fun lyricShareCardFilesToDelete(
    files: List<File>,
    nowMs: Long,
    maxFiles: Int = LyricShareCardCacheMaxFiles,
    minAgeMs: Long = LyricShareCardCacheMinAgeMs
): List<File> {
    require(maxFiles >= 0) { "Maximum cached lyric cards must not be negative" }
    require(minAgeMs >= 0L) { "Minimum lyric card cache age must not be negative" }
    return files
        .sortedByDescending { it.lastModified() }
        .drop(maxFiles)
        .filter { file -> nowMs - file.lastModified() >= minAgeMs }
}

private fun recycleBitmap(bitmap: Bitmap?) {
    if (bitmap != null && !bitmap.isRecycled) {
        bitmap.recycle()
    }
}
