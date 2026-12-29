package moe.ouom.neriplayer.data.local.media.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.net.toUri
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.MAX_EDITABLE_COVER_BYTES
import moe.ouom.neriplayer.data.local.media.MAX_EMBEDDED_COVER_CACHE_BYTES
import moe.ouom.neriplayer.data.local.media.MAX_EMBEDDED_COVER_CACHE_DIMENSION_PX
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.inspection.resolveInspectableLocalMedia
import moe.ouom.neriplayer.data.local.media.localMediaUriCandidates
import moe.ouom.neriplayer.data.model.SongItem

/** 原图解码以后最多这么多像素，按每像素 4 字节算是 16 MiB */
internal const val MAX_ORIGINAL_COVER_DECODED_PIXELS = 2048L * 2048L

/** 解码以后的长边，再长有的显卡就画不出来了 */
internal const val MAX_ORIGINAL_COVER_DECODED_SIDE = 4096

/** 比这还大的原图不去解码，边解码边缩小也要占不少内存 */
internal const val MAX_ORIGINAL_COVER_SOURCE_PIXELS = 4096L * 4096L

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

/** 去音频里找过原图以后的结果 */
sealed interface OriginalCover {
    class Sharper(val bitmap: Bitmap) : OriginalCover

    /** 用落盘的那张就好：它本来就是原图，或者原图大得不该解码、解不出来。以后也不用再找 */
    data object OnDisk : OriginalCover
}

/**
 * 按显示尺寸读取内嵌封面的原图
 *
 * 一次只读一张，解码完就放掉原始数据，留下的只有显示尺寸的成品，不超过 [MAX_ORIGINAL_COVER_DECODED_PIXELS]。
 * 系统接口只能把图片整张取出来，所以超过 16 MiB 的也会先占一下内存，只是不再解码
 */
class EmbeddedCoverOriginalReader(
    private val readPicture: suspend (Context, EmbeddedCoverOriginal) -> ByteArray? = ::readEmbeddedPicture
) {
    private val oneAtATime = Mutex()

    /** 封面短边缩到 [sidePx]，原图不够大时保持原样。这次没读成返回 null，下次还可以再试 */
    suspend fun read(context: Context, original: EmbeddedCoverOriginal, sidePx: Int, config: Bitmap.Config): OriginalCover? =
        oneAtATime.withLock {
            val picture = attempt { readPicture(context, original) }
            // 读音频的工夫里歌可能已经换了
            currentCoroutineContext().ensureActive()
            picture?.let { attempt { decodeOriginalCover(it, sidePx, config) } }
        }
}

private inline fun <T> attempt(step: () -> T?): T? = try {
    step()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    NPLogger.w(LOCAL_MEDIA_TAG, "read original cover failed: ${error::class.simpleName}, ${error.message}")
    null
} catch (error: OutOfMemoryError) {
    NPLogger.w(LOCAL_MEDIA_TAG, "read original cover ran out of memory: ${error.message}")
    null
}

/** 用当初生成缩略图的那种方式再读一遍，两次取到的才是同一张图 */
internal suspend fun readEmbeddedPicture(context: Context, original: EmbeddedCoverOriginal): ByteArray? =
    original.audio.firstNotNullOfOrNull { address ->
        // 读一个地址可能要很久，歌换了就不用再试下一个
        currentCoroutineContext().ensureActive()
        attempt { readMatchingPicture(context, address.toUri(), original.thumbnail) }
    }

private suspend fun readMatchingPicture(context: Context, uri: Uri, thumbnail: String): ByteArray? {
    val resolved = resolveInspectableLocalMedia(context, uri)
    // 有的存储光是查文件信息就很慢，这时歌可能已经换了，不用再把整张图读进来
    currentCoroutineContext().ensureActive()
    val (retrieverKey, tagLibKey) = embeddedCoverCacheKeys(uri, resolved)
    return when (thumbnail) {
        embeddedCoverFileName(retrieverKey) -> readPictureWithRetriever(context, resolved)
        embeddedCoverFileName(tagLibKey) -> readPictureWithTagLib(context, uri, resolved)
        else -> null
    }
}

internal fun decodeOriginalCover(picture: ByteArray, sidePx: Int, config: Bitmap.Config): OriginalCover {
    // 不超过 1 MiB 的当初就原样落盘了，没有更清楚的
    if (picture.size <= MAX_EMBEDDED_COVER_CACHE_BYTES || picture.size > MAX_EDITABLE_COVER_BYTES) return OriginalCover.OnDisk
    val bounds = decodeEmbeddedCoverBounds(picture) ?: return OriginalCover.OnDisk
    if (bounds.outWidth.toLong() * bounds.outHeight > MAX_ORIGINAL_COVER_SOURCE_PIXELS) return OriginalCover.OnDisk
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
    val bitmap = BitmapFactory.decodeByteArray(picture, 0, picture.size, options) ?: return OriginalCover.OnDisk
    bitmap.density = Bitmap.DENSITY_NONE
    return OriginalCover.Sharper(bitmap)
}

/** 短边不小于 [sidePx] 的前提下尽量少解码。超过上限时宁可小一点，也要接着减半 */
internal fun originalCoverSampleSize(width: Int, height: Int, sidePx: Int): Int {
    var sampleSize = 1
    while (
        min(width, height) / (sampleSize * 2) >= sidePx ||
        sampled(maxOf(width, height), sampleSize) > MAX_ORIGINAL_COVER_DECODED_SIDE ||
        sampled(width, sampleSize) * sampled(height, sampleSize) > MAX_ORIGINAL_COVER_DECODED_PIXELS
    ) {
        sampleSize *= 2
    }
    return sampleSize
}

/** 除不尽时 JPEG 会多解出一行，按多的算 */
private fun sampled(side: Int, sampleSize: Int): Long = (side + sampleSize - 1L) / sampleSize
