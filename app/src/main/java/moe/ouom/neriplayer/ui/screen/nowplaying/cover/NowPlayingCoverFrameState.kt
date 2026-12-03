package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.scale
import coil.compose.AsyncImagePainter
import moe.ouom.neriplayer.util.media.PLAYBACK_COVER_BITMAP_MAX_DIMENSION_PX
import moe.ouom.neriplayer.util.media.copyBitmapForRetainedDisplay
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import kotlin.math.min
import kotlin.math.roundToInt

internal const val NowPlayingCoverBitmapMaxDimensionPx = PLAYBACK_COVER_BITMAP_MAX_DIMENSION_PX
internal fun buildNowPlayingCoverRequest(
    coverUrl: String?,
    songKey: String?,
    coverCacheKey: String?,
    requestToken: Any = Unit
): NowPlayingCoverRequest? {
    val normalizedCoverUrl = normalizedCoverValue(coverUrl) ?: return null
    return NowPlayingCoverRequest(
        frame = NowPlayingCoverFrame(
            coverUrl = normalizedCoverUrl,
            cacheKey = coverCacheKey?.let { coverRequestCacheKey(it, normalizedCoverUrl) },
            ownerSongKey = songKey,
            requestToken = requestToken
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
    downloadPresenceVersion: Int,
    assetRootGeneration: Long,
    assetSongRevision: Long
): String {
    return listOf(
        "nowplaying-cover",
        coverUrl.orEmpty(),
        downloadPresenceVersion,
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

internal fun resolveNowPlayingCoverBitmap(
    state: AsyncImagePainter.State.Success,
    sizePx: Int
): ImageBitmap? = runCatching {
    val maxDimension = min(sizePx.coerceAtLeast(1), NowPlayingCoverBitmapMaxDimensionPx)
    decodeNowPlayingCoverDrawable(state.result.drawable, maxDimension)
}.getOrNull()

private fun decodeNowPlayingCoverDrawable(
    drawable: Drawable,
    maxDimension: Int
): ImageBitmap? = if (drawable is BitmapDrawable) {
    decodeNowPlayingBitmapDrawable(drawable.bitmap, maxDimension)
} else {
    drawable.toBitmap(
        width = maxDimension,
        height = maxDimension,
        config = Bitmap.Config.ARGB_8888
    ).asImageBitmap()
}

private fun decodeNowPlayingBitmapDrawable(
    sourceBitmap: Bitmap,
    maxDimension: Int
): ImageBitmap? {
    val scale = min(
        maxDimension.toFloat() / sourceBitmap.width.coerceAtLeast(1),
        maxDimension.toFloat() / sourceBitmap.height.coerceAtLeast(1)
    ).coerceAtMost(1f)
    return if (scale < 1f) scaledNowPlayingCoverBitmap(sourceBitmap, scale)
    else copyOriginalNowPlayingCoverBitmap(sourceBitmap)
}

private fun copyOriginalNowPlayingCoverBitmap(sourceBitmap: Bitmap): ImageBitmap? =
    copyBitmapForRetainedDisplay(sourceBitmap)?.asImageBitmap()

private fun scaledNowPlayingCoverBitmap(
    sourceBitmap: Bitmap,
    scale: Float
): ImageBitmap = sourceBitmap.scale(
    (sourceBitmap.width * scale).roundToInt().coerceAtLeast(1),
    (sourceBitmap.height * scale).roundToInt().coerceAtLeast(1),
    true
).asImageBitmap()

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
    visibleFrame: NowPlayingCoverFrame?
): Boolean = request != null && failedRequest == null &&
    !sameNowPlayingCoverSource(request.frame, visibleFrame)

internal fun nowPlayingCoverImageRequest(
    context: Context,
    frame: NowPlayingCoverFrame,
    sizePx: Int,
    offlineMode: Boolean
) = offlineCachedImageRequest(
    context = context,
    data = frame.coverUrl,
    sizePx = sizePx,
    allowHardware = false,
    crossfade = false,
    offlineMode = offlineMode,
    cacheKey = frame.cacheKey
)
