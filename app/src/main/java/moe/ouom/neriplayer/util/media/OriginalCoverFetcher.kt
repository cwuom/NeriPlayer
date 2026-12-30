package moe.ouom.neriplayer.util.media

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.Options
import coil.request.SuccessResult
import coil.size.pxOrElse
import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginalReader
import moe.ouom.neriplayer.data.local.media.cover.OriginalCover
import okio.Path.Companion.toOkioPath

private const val ORIGINAL_COVER_PARAMETER = "neri.cover.original"

/** 这次请求要的是音频里的原图，而不是落盘的缩略图 */
internal val ImageRequest.readsOriginalCover: Boolean
    get() = parameters.value<EmbeddedCoverOriginal>(ORIGINAL_COVER_PARAMETER) != null

/** 从音频里取到的原图，靠它和落盘的缩略图分开，不用看尺寸去猜 */
internal class OriginalCoverDrawable(resources: Resources, bitmap: Bitmap) : BitmapDrawable(resources, bitmap)

/** 这次有没有从音频里取到更清楚的。没去找过时是 null */
internal val SuccessResult.foundOriginalCover: Boolean?
    get() = if (request.readsOriginalCover) drawable is OriginalCoverDrawable else null

/**
 * 地址不变，改从音频里取原图
 *
 * 原图不进内存缓存：播放页自己会留着正在显示的那张，再缓存一份只是白占内存，音频换了封面还会拿到旧的。
 * 本地图片默认按 RGB_565 解码，铺满一页时渐变会一条一条的，原图改用和在线封面一样的 ARGB_8888
 */
internal fun ImageRequest.readingOriginalCover(original: EmbeddedCoverOriginal?): ImageRequest {
    if (original == null) return this
    val builder = newBuilder().setParameter(ORIGINAL_COVER_PARAMETER, original, memoryCacheKey = null)
        .memoryCachePolicy(CachePolicy.DISABLED)
        // 底下是同一张图的缩略图，淡入淡出反而会暗一下
        .crossfade(false)
    if (bitmapConfig == Bitmap.Config.RGB_565) builder.bitmapConfig(Bitmap.Config.ARGB_8888)
    return builder.build()
}

/** 这次没读成时算请求失败，画面上的缩略图留着，下次打开再试 */
internal class OriginalCoverFetcher(
    private val thumbnail: File,
    private val original: EmbeddedCoverOriginal,
    private val options: Options,
    private val reader: EmbeddedCoverOriginalReader
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val sidePx = options.size.width.pxOrElse { PLAYBACK_COVER_BITMAP_MAX_DIMENSION_PX }
        return when (val cover = reader.read(options.context, original, sidePx, options.config)) {
            is OriginalCover.Sharper ->
                DrawableResult(OriginalCoverDrawable(options.context.resources, cover.bitmap), isSampled = true, DataSource.DISK)
            OriginalCover.OnDisk -> SourceResult(ImageSource(thumbnail.toOkioPath()), null, DataSource.DISK)
            null -> throw IOException("Original cover is unavailable")
        }
    }

    class Factory(
        private val reader: EmbeddedCoverOriginalReader = EmbeddedCoverOriginalReader()
    ) : Fetcher.Factory<File> {
        override fun create(data: File, options: Options, imageLoader: ImageLoader): Fetcher? =
            options.parameters.value<EmbeddedCoverOriginal>(ORIGINAL_COVER_PARAMETER)
                ?.let { OriginalCoverFetcher(data, it, options, reader) }
    }
}
