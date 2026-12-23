@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.refresh

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.datasource.HttpDataSource
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl

internal fun shouldAttemptCachedPlaybackRepair(
    error: PlaybackException,
    isOfflineCache: Boolean,
    isYouTubeTrack: Boolean,
    isLocalSong: Boolean,
    missingReferenceFailure: (Throwable) -> Boolean = { PlayerDependencies.downloads.isMissingReferenceFailure(it) }
): Boolean {
    if (isOfflineCache) return true
    val missingLocalPlayback = isMissingLocalPlaybackError(error, missingReferenceFailure)
    if (isLocalSong) {
        // 迁移切根或源文件清理与 Media3 打开文件之间存在窄竞态。
        // 仅对明确的文件不存在重绑本地引用，不能把网络或解码错误当成迁移问题
        return missingLocalPlayback
    }
    if (missingLocalPlayback) {
        return true
    }
    if (isYouTubeTrack) {
        return shouldAttemptYouTubePlaybackRecovery(error, isOfflineCache)
    }
    return isRecoverableRemotePlaybackCacheError(error)
}

internal fun isMissingLocalPlaybackError(
    error: PlaybackException,
    missingReferenceFailure: (Throwable) -> Boolean = { PlayerDependencies.downloads.isMissingReferenceFailure(it) }
): Boolean {
    return error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
        missingReferenceFailure(error)
}

internal fun shouldRecoverMissingLocalPlayback(
    error: PlaybackException,
    isLocalSong: Boolean,
    currentUrl: String?,
    missingReferenceFailure: (Throwable) -> Boolean = { PlayerDependencies.downloads.isMissingReferenceFailure(it) }
): Boolean {
    if (!isLocalSong && !LocalSongSupport.isLocalMediaUri(currentUrl)) return false
    return isMissingLocalPlaybackError(error, missingReferenceFailure)
}

internal fun shouldInvalidateCachedResourceForPlaybackRecovery(
    error: PlaybackException
): Boolean = isRecoverableRemotePlaybackCacheError(error)

internal fun shouldInvalidateCacheForPlaybackRecovery(
    error: PlaybackException,
    isOfflineCache: Boolean
): Boolean {
    return shouldInvalidateCachedResourceForPlaybackRecovery(error) ||
        (isOfflineCache && isRecoverableCachedMediaFormatError(error))
}

internal fun shouldInvalidateCacheAfterPlaybackFailure(
    shouldInvalidateCache: Boolean,
    isOfflineCache: Boolean
): Boolean = shouldInvalidateCache && !isOfflineCache

internal fun isRecoverableRemotePlaybackCacheError(error: PlaybackException): Boolean {
    return error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
        (
            error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT &&
                !shouldTreatPlaybackFailureAsTrackEnd(error)
            )
}

internal fun shouldTreatPlaybackFailureAsTrackEnd(error: PlaybackException): Boolean {
    return error.stuckPlayerExceptionOrNull()?.stuckType ==
        StuckPlayerException.STUCK_PLAYING_NOT_ENDING
}

internal fun shouldAdvanceAfterStuckTrackEnd(
    error: PlaybackException,
    playbackRequested: Boolean
): Boolean = playbackRequested && shouldTreatPlaybackFailureAsTrackEnd(error)

private fun PlaybackException.stuckPlayerExceptionOrNull(): StuckPlayerException? {
    return generateSequence(cause) { it.cause }
        .filterIsInstance<StuckPlayerException>()
        .firstOrNull()
}

internal fun youtubePlaybackRecoveryStrategyForError(
    error: PlaybackException,
    song: SongItem?,
    isOfflineCache: Boolean
): YouTubePlaybackRecoveryStrategy? {
    if (song == null || !PlaybackMediaItemFactory.isYouTubeSource(song)) return null
    return resolveYouTubePlaybackRecoveryStrategy(error, isOfflineCache)
}

internal fun shouldAttemptYouTubePlaybackRecovery(
    error: PlaybackException,
    isOfflineCache: Boolean
): Boolean {
    return if (isOfflineCache) {
        isRecoverableYouTubeOfflineCacheError()
    } else {
        isRecoverableYouTubeRemotePlaybackError(error)
    }
}

internal fun resolveYouTubePlaybackRecoveryStrategy(
    error: PlaybackException,
    isOfflineCache: Boolean
): YouTubePlaybackRecoveryStrategy? {
    if (!shouldAttemptYouTubePlaybackRecovery(error, isOfflineCache)) return null
    return YouTubePlaybackRecoveryStrategy(
        preferredQualityOverride = YOUTUBE_STABLE_RECOVERY_QUALITY,
        requireDirect = shouldRequireDirectOnYouTubeRecovery(error, isOfflineCache),
        preferM4a = true,
        allowUnverifiedDirectFallback =
            error.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        rejectedStreamUrl = error.forbiddenStreamUrl()
    )
}

private fun PlaybackException.forbiddenStreamUrl(): String? =
    generateSequence(cause) { it.cause }
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull { it.responseCode == 403 }
        ?.dataSpec
        ?.uri
        ?.toString()

/** 播放器用不了的地址。只是没连上时地址可能还是好的，返回 null */
internal fun rejectedUrlOf(error: PlaybackException, currentUrl: String?): ModRejectedUrl? {
    val lost = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
    if (lost || currentUrl == null) return null
    val refused = generateSequence(error.cause) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
    return ModRejectedUrl(currentUrl, refused?.responseCode)
}

internal fun youtubePlaybackRecoveryStrategyForSeek(): YouTubePlaybackRecoveryStrategy {
    return YouTubePlaybackRecoveryStrategy(
        preferredQualityOverride = YOUTUBE_STABLE_RECOVERY_QUALITY,
        requireDirect = false,
        preferM4a = true,
        allowUnverifiedDirectFallback = false
    )
}

/**
 * googlevideo 拒了直链时不能再强制直链, 否则恢复必然拿回同一条 403
 *
 * 机房和被风控的出口上直链常年不可用, 只有放开这个约束才能落到 HLS
 */
internal fun shouldRequireDirectOnYouTubeRecovery(
    error: PlaybackException,
    isOfflineCache: Boolean
): Boolean {
    if (isOfflineCache) return true
    return error.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
}

private fun isRecoverableYouTubeOfflineCacheError(): Boolean = true

private fun isRecoverableYouTubeRemotePlaybackError(error: PlaybackException): Boolean {
    return error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
        (
            error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT &&
                !shouldTreatPlaybackFailureAsTrackEnd(error)
            ) ||
        isRecoverableCachedMediaFormatError(error)
}

private fun isRecoverableCachedMediaFormatError(error: PlaybackException): Boolean {
    return error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
        error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
}

internal const val YOUTUBE_STABLE_RECOVERY_QUALITY = "high"
