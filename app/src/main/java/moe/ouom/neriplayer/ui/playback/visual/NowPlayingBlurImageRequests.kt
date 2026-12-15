package moe.ouom.neriplayer.ui.playback.visual

import android.content.Context
import android.graphics.Bitmap
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import moe.ouom.neriplayer.ui.theme.background.BlurTransformation
import moe.ouom.neriplayer.util.media.imageDiskCacheKey

internal fun nowPlayingBlurImageCacheKey(
    coverUrl: String?,
    blurStrength: Float?,
    assetVersion: String
): String = "nowplaying-blur:$coverUrl:$blurStrength:$assetVersion"

internal fun nowPlayingBlurNetworkCachePolicy(
    offlineMode: Boolean,
    coverUrl: String?
): CachePolicy = if (shouldDisableNowPlayingBlurNetwork(offlineMode, coverUrl)) {
    CachePolicy.DISABLED
} else {
    CachePolicy.ENABLED
}

private fun nowPlayingBlurTransformations(
    context: Context,
    blurStrength: Float?
): List<BlurTransformation> {
    val strength = normalizedNowPlayingBlurStrength(blurStrength)
    return if (strength > 0f) listOf(BlurTransformation(context, strength)) else emptyList()
}

internal fun normalizedNowPlayingBlurStrength(blurStrength: Float?): Float = blurStrength ?: 0f

internal fun nowPlayingBlurImageRequest(
    context: Context,
    coverUrl: String?,
    blurStrength: Float?,
    imageSizePx: Int,
    assetVersion: String,
    offlineMode: Boolean
): ImageRequest.Builder {
    val cacheKey = nowPlayingBlurImageCacheKey(coverUrl, blurStrength, assetVersion)
    return ImageRequest.Builder(context)
        .data(coverUrl)
        .allowHardware(false)
        .bitmapConfig(Bitmap.Config.RGB_565)
        .size(imageSizePx)
        .precision(Precision.INEXACT)
        .memoryCacheKey(cacheKey)
        // 磁盘只缓存原图字节，远程封面联网时与其他界面共用 URL 条目；离线先读升级前的组合键，再回退到 URL 条目
        .diskCacheKey(imageDiskCacheKey(coverUrl, cacheKey, offlineMode))
        .networkCachePolicy(nowPlayingBlurNetworkCachePolicy(offlineMode, coverUrl))
        .transformations(nowPlayingBlurTransformations(context, blurStrength))
}

internal fun preloadNowPlayingBlurCovers(
    hasCoverBlur: Boolean,
    covers: List<NowPlayingBlurCoverRequest>,
    enqueue: (NowPlayingBlurCoverRequest) -> Unit
) {
    if (!hasCoverBlur) return
    covers.forEach(enqueue)
}
