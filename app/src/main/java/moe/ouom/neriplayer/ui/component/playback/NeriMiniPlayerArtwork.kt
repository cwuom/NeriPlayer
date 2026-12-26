package moe.ouom.neriplayer.ui.component.playback
/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.component/NeriMiniPlayer
 * Created: 2025/8/8
 */

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.core.graphics.drawable.toBitmap
import coil.request.ImageRequest
import kotlin.math.min
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.component.common.CoverSwap
import moe.ouom.neriplayer.util.media.PLAYBACK_COVER_BITMAP_MAX_DIMENSION_PX
import moe.ouom.neriplayer.util.media.copyBitmapForRetainedDisplay
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest

internal const val MINI_PLAYER_COVER_CLEAR_DELAY_MS = 900L
internal const val MINI_PLAYER_COVER_FRAME_CACHE_LIMIT = 4

internal fun String?.trimmedNonEmptyOrNull(): String? = this?.trim()?.takeIf(String::isNotEmpty)

internal fun resolveMiniPlayerDisplayedCoverUrl(
    requestedCoverUrl: String?,
    displayedCoverUrl: String?,
    requestSucceeded: Boolean,
    clearDelayElapsed: Boolean = false
): String? {
    val requested = requestedCoverUrl.trimmedNonEmptyOrNull()
    val displayed = displayedCoverUrl.trimmedNonEmptyOrNull()
    return when {
        requested == null && clearDelayElapsed -> null
        requested == null -> displayed
        requested == displayed || requestSucceeded -> requested
        else -> displayed
    }
}

internal fun miniPlayerCoverIdentityKey(
    identityKey: String?,
    coverUrl: String?
): String? {
    return identityKey.trimmedNonEmptyOrNull() ?: coverUrl.trimmedNonEmptyOrNull()
}

internal fun sameMiniPlayerCoverRequest(
    first: MiniPlayerCoverFrame?,
    second: MiniPlayerCoverFrame?
): Boolean {
    if (first == null || second == null) return first == second
    return first.coverUrl == second.coverUrl &&
        first.identityKey == second.identityKey &&
        first.requestToken == second.requestToken
}

internal fun sameMiniPlayerCoverFrame(
    first: MiniPlayerCoverFrame?,
    second: MiniPlayerCoverFrame?
): Boolean {
    if (first == null || second == null) return first == second
    return first.coverUrl == second.coverUrl && first.identityKey == second.identityKey
}

internal fun shouldCommitMiniPlayerCoverRequest(
    completedRequest: MiniPlayerCoverFrame,
    latestRequest: MiniPlayerCoverFrame?
): Boolean = sameMiniPlayerCoverRequest(completedRequest, latestRequest)

internal fun shouldCommitMiniPlayerCoverFrame(
    completedFrame: MiniPlayerCoverFrame,
    latestRequestedFrame: MiniPlayerCoverFrame?,
    latestRetainedFrame: MiniPlayerCoverFrame?,
    currentIdentityKey: String?
): Boolean {
    latestRequestedFrame?.let { requestedFrame ->
        return sameMiniPlayerCoverRequest(completedFrame, requestedFrame)
    }
    val retainedFrame = latestRetainedFrame ?: return false
    if (!sameMiniPlayerCoverRequest(completedFrame, retainedFrame)) return false
    val normalizedCurrentIdentity = currentIdentityKey.trimmedNonEmptyOrNull()
    return normalizedCurrentIdentity == null ||
        completedFrame.identityKey == normalizedCurrentIdentity
}

internal fun shouldClearMiniPlayerRetainedCoverAfterGrace(
    requestedFrame: MiniPlayerCoverFrame?,
    retainedFrame: MiniPlayerCoverFrame?,
    failedFrame: MiniPlayerCoverFrame?,
    clearDelayElapsed: Boolean,
    hasCurrentSong: Boolean = true
): Boolean {
    if (!clearDelayElapsed || retainedFrame == null || hasCurrentSong) return false
    if (requestedFrame == null) return true
    return failedFrame != null &&
        sameMiniPlayerCoverRequest(requestedFrame, failedFrame)
}

internal fun resolveMiniPlayerVisibleCoverFrame(
    requestedFrame: MiniPlayerCoverFrame?,
    displayedFrame: MiniPlayerCoverFrame?,
    cachedFrame: MiniPlayerCoverFrame?,
    retainedFrame: MiniPlayerCoverFrame?,
    hasCurrentSong: Boolean = true,
    failedFrame: MiniPlayerCoverFrame? = null,
    clearRetainedFrame: Boolean = false
): MiniPlayerCoverFrame? {
    if (!hasCurrentSong || clearRetainedFrame) return null
    val retained = resolveMiniPlayerRetainedCoverFrame(
        requestedFrame = requestedFrame,
        cachedFrame = cachedFrame,
        displayedFrame = displayedFrame,
        retainedFrame = retainedFrame
    )
    if (
        retained != null &&
        (retained.decodedBitmap != null || !isFailedMiniPlayerCoverRequest(retained, failedFrame))
    ) {
        return retained
    }
    return requestedFrame?.takeUnless { frame -> isFailedMiniPlayerCoverRequest(frame, failedFrame) }
}

// 尚未解码的旧封面若与新请求是同一张图, 改用新请求的令牌, 避免旧回调覆盖新请求
private fun resolveMiniPlayerRetainedCoverFrame(
    requestedFrame: MiniPlayerCoverFrame?,
    cachedFrame: MiniPlayerCoverFrame?,
    displayedFrame: MiniPlayerCoverFrame?,
    retainedFrame: MiniPlayerCoverFrame?
): MiniPlayerCoverFrame? {
    val retainedCandidate = cachedFrame ?: displayedFrame ?: retainedFrame
    val adoptRequest = retainedCandidate != null &&
        requestedFrame != null &&
        retainedCandidate.decodedBitmap == null &&
        sameMiniPlayerCoverFrame(retainedCandidate, requestedFrame)
    return if (adoptRequest) requestedFrame else retainedCandidate
}

private fun isFailedMiniPlayerCoverRequest(
    frame: MiniPlayerCoverFrame,
    failedFrame: MiniPlayerCoverFrame?
): Boolean = failedFrame != null && sameMiniPlayerCoverRequest(frame, failedFrame)

internal fun miniPlayerCoverCacheKey(frame: MiniPlayerCoverFrame): String {
    return "${frame.identityKey}|data=${frame.coverUrl}"
}

/**
 * 封面解码后要留一份副本。硬件位图得从显存读回来，会卡住切歌那一帧，因此直接解码成普通位图
 */
internal fun miniPlayerCoverRequest(context: Context, frame: MiniPlayerCoverFrame, offlineMode: Boolean): ImageRequest =
    fastScrollableImageRequest(
        context = context,
        data = frame.coverUrl,
        sizePx = PLAYBACK_COVER_BITMAP_MAX_DIMENSION_PX,
        crossfade = false,
        offlineMode = offlineMode,
        cacheKey = miniPlayerCoverCacheKey(frame)
    ).newBuilder().allowHardware(false).build()

internal fun resolveMiniPlayerCoverBitmap(drawable: Drawable): ImageBitmap? {
    return runCatching {
        val maxDimension = PLAYBACK_COVER_BITMAP_MAX_DIMENSION_PX
        if (drawable is BitmapDrawable) {
            val sourceBitmap = drawable.bitmap
            val scale = min(
                maxDimension.toFloat() / sourceBitmap.width.coerceAtLeast(1),
                maxDimension.toFloat() / sourceBitmap.height.coerceAtLeast(1)
            ).coerceAtMost(1f)
            if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    sourceBitmap,
                    (sourceBitmap.width * scale).roundToInt().coerceAtLeast(1),
                    (sourceBitmap.height * scale).roundToInt().coerceAtLeast(1),
                    true
                ).asImageBitmap()
            } else {
                copyBitmapForRetainedDisplay(sourceBitmap)?.asImageBitmap()
            }
        } else {
            drawable.toBitmap(
                width = maxDimension,
                height = maxDimension,
                config = Bitmap.Config.ARGB_8888
            ).asImageBitmap()
        }
    }.getOrNull()
}

/** 小封面。[fades] 为 true 时换歌会叠着过渡，手机上的封面跟着手指滑动，不需要这一层 */
@Composable
internal fun MiniPlayerCoverImage(frame: MiniPlayerCoverFrame, fades: Boolean, modifier: Modifier) =
    if (fades) CoverSwap(frame, modifier, key = { it.identityKey }) { MiniPlayerCoverPixels(it, Modifier.fillMaxSize()) }
    else MiniPlayerCoverPixels(frame, modifier)

@Composable
private fun MiniPlayerCoverPixels(frame: MiniPlayerCoverFrame, modifier: Modifier) {
    frame.decodedBitmap?.let { Image(bitmap = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier) }
}
