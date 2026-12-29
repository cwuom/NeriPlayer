package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.scale
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.util.media.PLAYBACK_COVER_BITMAP_MAX_DIMENSION_PX
import moe.ouom.neriplayer.util.media.copyBitmapForRetainedDisplay
import moe.ouom.neriplayer.util.media.isRemoteImageSource
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import moe.ouom.neriplayer.util.media.readingOriginalCover
import kotlin.math.min
import kotlin.math.roundToInt

// 主封面按实际显示边长取图，1440 覆盖 QHD 手机竖屏和平板沉浸封面，同时限制单帧内存
internal const val NowPlayingCoverDisplayMaxDimensionPx = 1440
// 迷你播放器交接和常驻缓存仍用 512 副本，跨页面常驻的位图内存不随显示帧变大
internal const val NowPlayingCoverHandoffMaxDimensionPx = PLAYBACK_COVER_BITMAP_MAX_DIMENSION_PX

internal fun nowPlayingCoverDisplayTargetPx(sizePx: Int): Int =
    sizePx.coerceIn(1, NowPlayingCoverDisplayMaxDimensionPx)

internal fun buildNowPlayingCoverRequest(
    coverUrl: String?,
    songKey: String?,
    coverCacheKey: String?,
    requestToken: Any = Unit,
    original: EmbeddedCoverOriginal? = null
): NowPlayingCoverRequest? {
    val normalizedCoverUrl = normalizedCoverValue(coverUrl) ?: return null
    return NowPlayingCoverRequest(
        frame = NowPlayingCoverFrame(
            coverUrl = normalizedCoverUrl,
            cacheKey = coverCacheKey?.let { coverRequestCacheKey(it, normalizedCoverUrl) },
            ownerSongKey = songKey,
            requestToken = requestToken,
            original = original
        ),
        songKey = songKey,
        requestToken = requestToken
    )
}

private fun normalizedCoverValue(value: String?): String? =
    value?.trim()?.takeIf(String::isNotEmpty)

private fun coverRequestCacheKey(cacheKey: String, coverUrl: String): String =
    "$cacheKey|data=$coverUrl"

internal fun buildNowPlayingCoverCacheKey(
    coverUrl: String?,
    assetRootGeneration: Long,
    assetSongRevision: Long
): String {
    return listOf(
        "nowplaying-cover",
        coverUrl.orEmpty(),
        assetRootGeneration,
        assetSongRevision
    ).joinToString("|")
}

internal fun resolveNowPlayingCoverOwnerKey(
    currentSongKey: String?,
    parentSongKey: String?
): String? = currentSongKey ?: parentSongKey

internal fun resolveNowPlayingCoverCacheKeys(
    requestSongKey: String?,
    latestRequestSongKey: String?,
    latestSongKeyAliases: List<String>
): List<String> {
    val key = normalizedCoverValue(requestSongKey) ?: return emptyList()
    if (key != latestRequestSongKey) return listOf(key)
    return listOf(key).plus(latestSongKeyAliases.mapNotNull(::normalizedCoverValue)).distinct()
}

internal fun shouldCommitNowPlayingCoverRequest(
    completedRequest: NowPlayingCoverRequest,
    latestRequest: NowPlayingCoverRequest?
): Boolean = completedRequest == latestRequest

internal fun shouldHandleNowPlayingCoverError(
    failedRequest: NowPlayingCoverRequest?,
    latestRequest: NowPlayingCoverRequest?
): Boolean {
    return failedRequest != null && latestRequest != null &&
        shouldCommitNowPlayingCoverRequest(failedRequest, latestRequest)
}

internal fun sameNowPlayingCoverFrame(
    first: NowPlayingCoverFrame?,
    second: NowPlayingCoverFrame?
): Boolean {
    if (first == null || second == null) return first == second
    return first.coverUrl == second.coverUrl
}

private fun sameNowPlayingCoverSource(
    first: NowPlayingCoverFrame?,
    second: NowPlayingCoverFrame?
): Boolean {
    if (first == null || second == null) return first == second
    return first.coverUrl == second.coverUrl &&
        first.cacheKey == second.cacheKey &&
        first.ownerSongKey == second.ownerSongKey
}

internal fun shouldKeepNowPlayingCoverVisible(
    currentSongKey: String?,
    displayedFrame: NowPlayingCoverFrame?,
    requestedFrame: NowPlayingCoverFrame?
): Boolean {
    return currentSongKey != null || displayedFrame != null || requestedFrame != null
}

internal fun sameNowPlayingCoverRequestFrame(
    first: NowPlayingCoverFrame?,
    second: NowPlayingCoverFrame?
): Boolean = first?.requestIdentity() == second?.requestIdentity()

private data class NowPlayingCoverRequestIdentity(
    val coverUrl: String,
    val cacheKey: String?,
    val ownerSongKey: String?,
    val requestToken: Any
)

private fun NowPlayingCoverFrame.requestIdentity(): NowPlayingCoverRequestIdentity =
    NowPlayingCoverRequestIdentity(coverUrl, cacheKey, ownerSongKey, requestToken)

internal data class NowPlayingCoverRequestInput(
    val coverUrl: String?,
    val songKey: String?,
    val cacheKey: String?,
    val clearCover: Boolean = false,
    val original: EmbeddedCoverOriginal? = null
)

internal data class NowPlayingCoverSource(
    val coverUrl: String?,
    val songKey: String?,
    val songKeyAliases: List<String>,
    val cacheKey: String,
    val contentDescription: String,
    val clearCover: Boolean = false,
    /** 封面是从音频里取出来的缩略图时，原图在哪里 */
    val original: EmbeddedCoverOriginal? = null
)

internal data class NowPlayingCoverHandoff(
    val bitmap: ImageBitmap,
    val decodedTargetPx: Int?
)

internal data class NowPlayingDecodedCover(
    val display: ImageBitmap,
    val targetPx: Int,
    val handoff: NowPlayingCoverHandoff,
    /** 取到的只是缩略图时，原图在哪里 */
    val original: EmbeddedCoverOriginal? = null
)

/** 在主线程只取出源位图；非位图 Drawable 可能正被界面绘制，仍在主线程按交接上限栅格化 */
internal fun nowPlayingCoverSourceBitmap(drawable: Drawable, targetPx: Int): Bitmap? = runCatching {
    if (drawable is BitmapDrawable) {
        drawable.bitmap
    } else {
        val rasterPx = min(targetPx, NowPlayingCoverHandoffMaxDimensionPx)
        drawable.toBitmap(width = rasterPx, height = rasterPx, config = Bitmap.Config.ARGB_8888)
    }
}.getOrNull()

/** 缩放和复制约 1000px 的位图要数毫秒，调用方需放到后台线程执行 */
internal fun decodeNowPlayingCover(source: Bitmap, targetPx: Int): NowPlayingDecodedCover? = runCatching {
    val display = displayNowPlayingCoverBitmap(source, targetPx) ?: return null
    // 高清帧有数 MB，先让 RenderThread 异步上传纹理，展开动画里首次绘制时不再同步上传
    display.prepareToDraw()
    val displayImage = display.asImageBitmap()
    NowPlayingDecodedCover(displayImage, targetPx, nowPlayingCoverHandoff(display, displayImage, targetPx))
}.getOrNull()

/**
 * 解码 [frame] 这次取到的 [source]，顺带认出它是不是大封面的缩略图
 *
 * 缩略图照样先放上去，画面不用等。它按交接副本的边长记，随后就会照 [needsSharperNowPlayingCover] 换成原图。
 * [foundOriginal] 是去音频里找过的结果，还没找过时是 null。找过以后都按显示边长记，没有更清楚的就忘掉原图，不会反复去读
 */
internal fun decodeNowPlayingCover(
    frame: NowPlayingCoverFrame,
    source: Bitmap,
    displayPx: Int,
    foundOriginal: Boolean? = null
): NowPlayingDecodedCover? {
    val shrunk = foundOriginal == null && frame.original?.mayBeSharperThan(source.width, source.height) == true
    val targetPx = if (shrunk) min(displayPx, NowPlayingCoverHandoffMaxDimensionPx) else displayPx
    return decodeNowPlayingCover(source, targetPx)?.copy(original = frame.original.takeIf { shrunk || foundOriginal == true })
}

/** 从音频里取来的大图离开画面以后，换成交接副本那么大的。本来就不大，或者不是从音频里取的，返回 null */
internal fun NowPlayingCoverFrame.withoutOriginalPixels(): NowPlayingCoverFrame? {
    val large = decodedBitmap?.takeIf { original != null && it.width > NowPlayingCoverHandoffMaxDimensionPx } ?: return null
    val small = decodeNowPlayingCover(large.asAndroidBitmap(), NowPlayingCoverHandoffMaxDimensionPx) ?: return null
    return copy(decodedBitmap = small.display, decodedTargetPx = small.targetPx)
}

/** 画面上已经是 [requested] 的缩略图时，返回原图在哪里。歌词页那样的小封面用缩略图就够清楚，不去读音频 */
internal fun originalBehindNowPlayingCover(
    requested: NowPlayingCoverFrame,
    visible: NowPlayingCoverFrame?,
    sizePx: Int
): EmbeddedCoverOriginal? = visible?.original?.takeIf {
    nowPlayingCoverDisplayTargetPx(sizePx) > NowPlayingCoverHandoffMaxDimensionPx && sameNowPlayingCoverSource(requested, visible)
}

/**
 * 封面区域都是正方形 Crop，Coil 也按 FILL 解码；先居中裁成正方形再按短边缩到目标边长，
 * 横版视频封面才不会在屏上被放大，单帧内存仍不超过 targetPx²。
 * 显示帧会比 Coil 的 Drawable 活得久，未裁剪缩放时也要持有独立副本
 */
private fun displayNowPlayingCoverBitmap(source: Bitmap, targetPx: Int): Bitmap? {
    if (source.isRecycled) return null
    val side = min(source.width, source.height).coerceAtLeast(1)
    val displaySide = min(side, targetPx)
    if (source.width == source.height && displaySide == side) return copyBitmapForRetainedDisplay(source)
    val scale = displaySide.toFloat() / side
    return Bitmap.createBitmap(
        source,
        (source.width - side) / 2,
        (source.height - side) / 2,
        side,
        side,
        Matrix().apply { setScale(scale, scale) },
        true
    )
}

private fun nowPlayingCoverHandoff(
    display: Bitmap,
    displayImage: ImageBitmap,
    targetPx: Int
): NowPlayingCoverHandoff {
    val scale = nowPlayingCoverFitScale(display, NowPlayingCoverHandoffMaxDimensionPx)
    if (scale >= 1f) return NowPlayingCoverHandoff(displayImage, targetPx)
    return NowPlayingCoverHandoff(
        scaledNowPlayingCoverBitmap(display, scale).asImageBitmap(),
        NowPlayingCoverHandoffMaxDimensionPx
    )
}

private fun nowPlayingCoverFitScale(source: Bitmap, maxDimension: Int): Float = min(
    maxDimension.toFloat() / source.width.coerceAtLeast(1),
    maxDimension.toFloat() / source.height.coerceAtLeast(1)
).coerceAtMost(1f)

private fun scaledNowPlayingCoverBitmap(
    sourceBitmap: Bitmap,
    scale: Float
): Bitmap = sourceBitmap.scale(
    (sourceBitmap.width * scale).roundToInt().coerceAtLeast(1),
    (sourceBitmap.height * scale).roundToInt().coerceAtLeast(1),
    true
)

/** 歌词页小封面与主封面共用 owner，较小目标的解码结果不能覆盖同一封面已有的清晰帧 */
internal fun hasSharperNowPlayingCoverFrame(
    frames: Iterable<NowPlayingCoverFrame>,
    frame: NowPlayingCoverFrame,
    targetPx: Int
): Boolean = frames.any { candidate ->
    candidate.decodedBitmap != null && (candidate.decodedTargetPx ?: 0) > targetPx &&
        (sameNowPlayingCoverRequestFrame(candidate, frame) || sameRemoteNowPlayingCover(candidate, frame))
}

// 远程封面的原图按 URL 落盘，缓存版本变化不会换图，版本切换期间也要挡住小尺寸结果；
// 本地封面换版本可能换了文件内容，只认同一请求
private fun sameRemoteNowPlayingCover(candidate: NowPlayingCoverFrame, frame: NowPlayingCoverFrame): Boolean =
    isRemoteImageSource(frame.coverUrl) && sameRetainedCoverOwner(candidate, frame)

internal fun retainNowPlayingCoverFrame(
    displayedFrame: NowPlayingCoverFrame?,
    hasCurrentSong: Boolean
): NowPlayingCoverFrame? {
    return displayedFrame.takeIf { hasCurrentSong }
}

internal fun shouldClearNowPlayingCoverFrame(
    currentSongKey: String?,
    requestedCoverUrl: String?,
    clearDelayElapsed: Boolean
): Boolean {
    return currentSongKey == null && requestedCoverUrl == null && clearDelayElapsed
}

internal fun shouldClearNowPlayingRetainedCoverAfterGrace(
    currentSongKey: String?,
    requestedCoverUrl: String?,
    hasRetainedFrame: Boolean,
    requestFailed: Boolean,
    clearDelayElapsed: Boolean
): Boolean {
    if (!clearDelayElapsed || !hasRetainedFrame) return false
    return shouldClearStoppedNowPlayingCover(currentSongKey, requestedCoverUrl, requestFailed)
}

private fun shouldClearStoppedNowPlayingCover(
    currentSongKey: String?, requestedCoverUrl: String?, requestFailed: Boolean
): Boolean = currentSongKey.isNullOrBlank() &&
    (normalizedCoverValue(requestedCoverUrl) == null || requestFailed)

internal fun shouldRetainNowPlayingCoverOnError(
    currentSongKey: String?,
    displayedFrame: NowPlayingCoverFrame?
): Boolean = currentSongKey != null || displayedFrame != null

internal fun resolveNowPlayingCoverRequestUrl(
    resolvedCoverUrl: String?,
    visualCoverUrl: String?,
    visualCoverSongKey: String?,
    currentSongKey: String?,
    resolvedCoverSongKey: String? = null,
    resolvedCoverOwnerRequired: Boolean = false
): String? {
    val resolved = normalizedCoverValue(resolvedCoverUrl)
    if (resolved != null && resolvedCoverBelongsToSong(
            resolvedCoverSongKey, currentSongKey, resolvedCoverOwnerRequired
        )) return resolved
    return visualCoverForSong(visualCoverUrl, visualCoverSongKey, currentSongKey)
}

private fun resolvedCoverBelongsToSong(
    resolvedSongKey: String?, currentSongKey: String?, ownerRequired: Boolean
): Boolean {
    if (resolvedSongKey != null) return currentSongKey == null || resolvedSongKey == currentSongKey
    return !ownerRequired
}

private fun visualCoverForSong(
    visualCoverUrl: String?, visualSongKey: String?, currentSongKey: String?
): String? {
    val visual = normalizedCoverValue(visualCoverUrl) ?: return null
    return visual.takeIf { currentSongKey != null &&
        (visualSongKey == null || visualSongKey == currentSongKey) }
}

internal fun resolveNowPlayingVisibleCoverFrame(
    displayedFrame: NowPlayingCoverFrame?,
    requestedFrame: NowPlayingCoverFrame?,
    hasCurrentSong: Boolean,
    cachedFrame: NowPlayingCoverFrame? = null,
    failedRequest: NowPlayingCoverRequest? = null,
    clearRetainedFrame: Boolean = false
): NowPlayingCoverFrame? {
    if (!hasCurrentSong || clearRetainedFrame) return null
    val failedFrame = failedRequest?.frame
    val retainedFrame = newestCompatibleCoverFrame(cachedFrame ?: displayedFrame, requestedFrame)
    if (retainedFrame?.decodedBitmap != null) return retainedFrame
    if (shouldShowPendingRetainedFrame(retainedFrame, failedFrame)) return retainedFrame
    return visibleRequestedCoverFrame(requestedFrame, failedFrame)
}

private fun visibleRequestedCoverFrame(
    requested: NowPlayingCoverFrame?, failed: NowPlayingCoverFrame?
): NowPlayingCoverFrame? = requested?.takeUnless { isFailedCoverFrame(it, failed) }

private fun newestCompatibleCoverFrame(
    retained: NowPlayingCoverFrame?, requested: NowPlayingCoverFrame?
): NowPlayingCoverFrame? {
    if (retained == null || requested == null) return retained
    if (retained.decodedBitmap != null) return retained
    return requested.takeIf { sameNowPlayingCoverSource(retained, it) } ?: retained
}

private fun shouldShowPendingRetainedFrame(
    retained: NowPlayingCoverFrame?, failed: NowPlayingCoverFrame?
): Boolean = retained != null && !isFailedCoverFrame(retained, failed)

private fun isFailedCoverFrame(
    frame: NowPlayingCoverFrame, failed: NowPlayingCoverFrame?
): Boolean = failed != null && sameNowPlayingCoverRequestFrame(frame, failed)

internal fun isNowPlayingCachedCoverFrameCompatible(
    cachedFrame: NowPlayingCoverFrame?,
    requestedFrame: NowPlayingCoverFrame?
): Boolean {
    if (!hasDecodedCoverFrame(cachedFrame)) return false
    return requestedFrame == null || sameNowPlayingCoverSource(cachedFrame, requestedFrame)
}

internal fun isNowPlayingRetainedCoverFrameCompatible(
    cachedFrame: NowPlayingCoverFrame?,
    requestedFrame: NowPlayingCoverFrame?
): Boolean {
    if (!hasDecodedCoverFrame(cachedFrame)) return false
    return requestedFrame == null || sameRetainedCoverOwner(requireNotNull(cachedFrame), requestedFrame)
}

private fun hasDecodedCoverFrame(frame: NowPlayingCoverFrame?): Boolean =
    frame?.decodedBitmap != null

private fun sameRetainedCoverOwner(
    cachedFrame: NowPlayingCoverFrame, requestedFrame: NowPlayingCoverFrame
): Boolean = cachedFrame.coverUrl == requestedFrame.coverUrl &&
    cachedFrame.ownerSongKey == requestedFrame.ownerSongKey

internal fun shouldAnimateNowPlayingCoverFrame(
    previousFrame: NowPlayingCoverFrame?,
    targetFrame: NowPlayingCoverFrame?
): Boolean {
    if (previousFrame == null || targetFrame == null) return false
    return !sameNowPlayingCoverFrame(previousFrame, targetFrame)
}

internal fun normalizedCoverAliases(songKey: String?, songKeyAliases: List<String>): List<String> =
    listOfNotNull(songKey).plus(songKeyAliases).filter(String::isNotBlank).distinct()

internal fun shouldPreloadNowPlayingCover(
    request: NowPlayingCoverRequest?,
    failedRequest: NowPlayingCoverRequest?,
    visibleFrame: NowPlayingCoverFrame?,
    sizePx: Int = 0
): Boolean = request != null && failedRequest == null &&
    (!sameNowPlayingCoverSource(request.frame, visibleFrame) || needsSharperNowPlayingCover(visibleFrame, sizePx))

// 交接副本或歌词页小封面解码的帧低于当前显示边长时，后台按显示尺寸再取一次并原地替换
private fun needsSharperNowPlayingCover(frame: NowPlayingCoverFrame?, sizePx: Int): Boolean {
    val decodedTargetPx = frame?.decodedTargetPx ?: return false
    return frame.decodedBitmap != null && decodedTargetPx < nowPlayingCoverDisplayTargetPx(sizePx)
}

internal fun nowPlayingCoverImageRequest(
    context: Context,
    frame: NowPlayingCoverFrame,
    sizePx: Int,
    offlineMode: Boolean,
    original: EmbeddedCoverOriginal? = null
) = offlineCachedImageRequest(
    context = context,
    data = frame.coverUrl,
    sizePx = sizePx,
    allowHardware = false,
    crossfade = false,
    offlineMode = offlineMode,
    cacheKey = frame.cacheKey
).readingOriginalCover(original)
