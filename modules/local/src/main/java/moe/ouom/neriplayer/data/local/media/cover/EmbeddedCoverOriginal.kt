package moe.ouom.neriplayer.data.local.media.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.net.toUri
import kotlin.math.min
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.MAX_EDITABLE_COVER_BYTES
import moe.ouom.neriplayer.data.local.media.MAX_EDITABLE_COVER_DECODE_PIXELS
import moe.ouom.neriplayer.data.local.media.MAX_EMBEDDED_COVER_CACHE_DIMENSION_PX
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.inspection.resolveInspectableLocalMedia
import moe.ouom.neriplayer.data.local.media.localMediaUriCandidates
import moe.ouom.neriplayer.data.model.SongItem

/** 原图解码以后最多这么多像素，按每像素 4 字节算是 16 MiB */
internal const val MAX_ORIGINAL_COVER_DECODED_PIXELS = 2048L * 2048L

/** 每次减半直到不超过上限，所以缩过的封面长边总在这个范围里；JPEG 减半时会向上取整，多留 1 px */
private val SHRUNK_COVER_SIDES = MAX_EMBEDDED_COVER_CACHE_DIMENSION_PX / 2..MAX_EMBEDDED_COVER_CACHE_DIMENSION_PX + 1

private val THUMBNAIL_NAME = Regex("[0-9a-f]{64}\\.jpg")

/**
 * 一张内嵌封面的原图在哪里
 *
 * 超过 1 MiB 的内嵌封面，落盘的只是一张缩到 512 px 以内的缩略图，列表够用，铺满播放页就糊了。
 * 原图不另外存一份，要看清楚时再打开音频现取，见 [EmbeddedCoverOriginalReader]
 */
data class EmbeddedCoverOriginal(
    /** 缩略图的文件名，由音频地址和读取方式算出来，靠它认出是哪一张 */
    internal val thumbnail: String,
    internal val audio: List<String>
) {
    /** 缩略图是 [width]×[height] 时，音频里还可能有更清楚的 */
    fun mayBeSharperThan(width: Int, height: Int): Boolean = maxOf(width, height) in SHRUNK_COVER_SIDES

    companion object {
        /** [coverUrl] 不是从这首歌里取出来的缩略图时返回 null。只看地址，不碰文件 */
        fun of(song: SongItem?, coverUrl: String?): EmbeddedCoverOriginal? {
            val thumbnail = coverUrl?.substringAfterLast("/$EMBEDDED_COVER_DIRECTORY/", "").orEmpty()
            if (song == null || !THUMBNAIL_NAME.matches(thumbnail)) return null
            val audio = song.localMediaUriCandidates().map(Uri::toString)
            return if (audio.isEmpty()) null else EmbeddedCoverOriginal(thumbnail, audio)
        }
    }
}

/** 从音频里取出来的封面。[shrunk] 表示原图还要更大，换个大尺寸再取一次会更清楚 */
class OriginalCover(val bitmap: Bitmap, val shrunk: Boolean)

/**
 * 按显示尺寸读取内嵌封面的原图
 *
 * 一次只读一张，读完就放掉原始数据，所以同时占用的最多是一份原始数据（不超过 16 MiB）
 * 加上一张解码中的图（不超过 [MAX_ORIGINAL_COVER_DECODED_PIXELS]）和缩到显示尺寸的成品
 */
class EmbeddedCoverOriginalReader(
    private val readPicture: (Context, EmbeddedCoverOriginal) -> ByteArray? = ::readEmbeddedPicture
) {
    private val oneAtATime = Mutex()

    /** 封面短边缩到 [sidePx]，原图不够大时保持原样。取不到或者太大时返回 null，调用方接着用缩略图 */
    suspend fun read(context: Context, original: EmbeddedCoverOriginal, sidePx: Int, config: Bitmap.Config): OriginalCover? =
        oneAtATime.withLock {
            val picture = attempt { readPicture(context, original) } ?: return@withLock null
            // 读音频的工夫里歌可能已经换了
            currentCoroutineContext().ensureActive()
            attempt { decodeOriginalCover(picture, sidePx, config) }
        }
}

private inline fun <T> attempt(step: () -> T?): T? = try {
    step()
} catch (error: Exception) {
    NPLogger.w(LOCAL_MEDIA_TAG, "read original cover failed: ${error::class.simpleName}, ${error.message}")
    null
} catch (error: OutOfMemoryError) {
    NPLogger.w(LOCAL_MEDIA_TAG, "read original cover ran out of memory: ${error.message}")
    null
}

/** 用当初生成缩略图的那种方式再读一遍，两次取到的才是同一张图 */
internal fun readEmbeddedPicture(context: Context, original: EmbeddedCoverOriginal): ByteArray? =
    original.audio.firstNotNullOfOrNull { address -> attempt { readMatchingPicture(context, address.toUri(), original.thumbnail) } }

private fun readMatchingPicture(context: Context, uri: Uri, thumbnail: String): ByteArray? {
    val resolved = resolveInspectableLocalMedia(context, uri)
    val (retrieverKey, tagLibKey) = embeddedCoverCacheKeys(uri, resolved)
    return when (thumbnail) {
        embeddedCoverFileName(retrieverKey) -> readPictureWithRetriever(context, resolved)
        embeddedCoverFileName(tagLibKey) -> readPictureWithTagLib(context, uri, resolved)
        else -> null
    }
}

internal fun decodeOriginalCover(picture: ByteArray, sidePx: Int, config: Bitmap.Config): OriginalCover? {
    if (picture.size > MAX_EDITABLE_COVER_BYTES) return null
    val bounds = decodeEmbeddedCoverBounds(picture) ?: return null
    if (bounds.outWidth.toLong() * bounds.outHeight > MAX_EDITABLE_COVER_DECODE_PIXELS) return null
    val sampleSize = originalCoverSampleSize(bounds.outWidth, bounds.outHeight, sidePx)
    val side = min(bounds.outWidth, bounds.outHeight) / sampleSize
    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = config
        if (side > sidePx) {
            // 解码器自己缩到目标尺寸，返回时只剩成品
            inDensity = side
            inTargetDensity = sidePx
        }
    }
    val bitmap = BitmapFactory.decodeByteArray(picture, 0, picture.size, options) ?: return null
    bitmap.density = Bitmap.DENSITY_NONE
    return OriginalCover(bitmap, shrunk = side >= sidePx && min(bounds.outWidth, bounds.outHeight) > sidePx)
}

/** 短边不小于 [sidePx] 的前提下尽量少解码。像素超过上限时宁可小一点，也要接着减半 */
internal fun originalCoverSampleSize(width: Int, height: Int, sidePx: Int): Int {
    var sampleSize = 1
    while (
        min(width, height) / (sampleSize * 2) >= sidePx ||
        (width / sampleSize).toLong() * (height / sampleSize) > MAX_ORIGINAL_COVER_DECODED_PIXELS
    ) {
        sampleSize *= 2
    }
    return sampleSize
}
