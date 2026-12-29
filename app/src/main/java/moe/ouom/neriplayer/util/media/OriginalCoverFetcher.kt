package moe.ouom.neriplayer.util.media

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.request.Options
import coil.size.pxOrElse
import java.io.File
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginalReader
import okio.Path.Companion.toOkioPath

private const val ORIGINAL_COVER_PARAMETER = "neri.cover.original"

/** 这次请求要的是音频里的原图，而不是落盘的缩略图 */
internal val ImageRequest.readsOriginalCover: Boolean
    get() = parameters.value<EmbeddedCoverOriginal>(ORIGINAL_COVER_PARAMETER) != null

/**
 * 地址不变，改从音频里取原图。内存缓存另用一个键，不然会一直命中先前的缩略图。
 *
 * 本地图片默认按 RGB_565 解码，放大到整页时渐变会一条一条的，原图改用和在线封面一样的 ARGB_8888
 */
internal fun ImageRequest.readingOriginalCover(original: EmbeddedCoverOriginal?): ImageRequest {
    if (original == null) return this
    val builder = newBuilder().setParameter(ORIGINAL_COVER_PARAMETER, original, memoryCacheKey = ORIGINAL_COVER_PARAMETER)
    if (bitmapConfig == Bitmap.Config.RGB_565) builder.bitmapConfig(Bitmap.Config.ARGB_8888)
    memoryCacheKey?.let { builder.memoryCacheKey(MemoryCache.Key("${it.key}|$ORIGINAL_COVER_PARAMETER", it.extras)) }
    return builder.build()
}

/** 取不到原图时退回缩略图，界面不会因此缺一张封面 */
internal class OriginalCoverFetcher(
    private val thumbnail: File,
    private val original: EmbeddedCoverOriginal,
    private val options: Options,
    private val reader: EmbeddedCoverOriginalReader
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val sidePx = options.size.width.pxOrElse { PLAYBACK_COVER_BITMAP_MAX_DIMENSION_PX }
        val cover = reader.read(options.context, original, sidePx, options.config)
            ?: return SourceResult(ImageSource(thumbnail.toOkioPath()), null, DataSource.DISK)
        return DrawableResult(BitmapDrawable(options.context.resources, cover.bitmap), cover.shrunk, DataSource.DISK)
    }

    class Factory(
        private val reader: EmbeddedCoverOriginalReader = EmbeddedCoverOriginalReader()
    ) : Fetcher.Factory<File> {
        override fun create(data: File, options: Options, imageLoader: ImageLoader): Fetcher? =
            options.parameters.value<EmbeddedCoverOriginal>(ORIGINAL_COVER_PARAMETER)
                ?.let { OriginalCoverFetcher(data, it, options, reader) }
    }
}
