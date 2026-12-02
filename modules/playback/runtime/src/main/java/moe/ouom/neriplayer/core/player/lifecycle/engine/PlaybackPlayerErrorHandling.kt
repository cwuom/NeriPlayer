package moe.ouom.neriplayer.core.player.lifecycle.engine

import androidx.media3.common.PlaybackException
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.lifecycle.handleServerPlaybackError
import moe.ouom.neriplayer.core.player.playback.playbackFailureRecoveryOwner
import moe.ouom.neriplayer.core.player.policy.pending.shouldAcceptPlayerCallback
import moe.ouom.neriplayer.core.player.resolver.youtube.YouTubeSeekRefreshPolicy
import moe.ouom.neriplayer.core.player.url.currentPlaybackCacheKeyForRecovery
import moe.ouom.neriplayer.core.player.url.shouldAdvanceAfterStuckTrackEnd
import moe.ouom.neriplayer.core.player.url.shouldInvalidateCacheAfterPlaybackFailure
import moe.ouom.neriplayer.core.player.url.shouldInvalidateCacheForPlaybackRecovery
import moe.ouom.neriplayer.core.player.url.shouldRecoverMissingLocalPlayback
import moe.ouom.neriplayer.core.player.url.shouldTreatPlaybackFailureAsTrackEnd
import moe.ouom.neriplayer.core.player.url.tryBeginUrlRefreshAfterPlaybackError
import moe.ouom.neriplayer.core.player.url.youtubePlaybackRecoveryStrategyForError
import moe.ouom.neriplayer.core.player.watchdog.cancelPlaybackStartupWatchdog
import moe.ouom.neriplayer.core.player.watchdog.resetPlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.trySwitchToNextPlaybackCandidateForRecovery
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlayerEvent

/** 按顺序尝试：丢弃过期回调、当作曲目结束、服务端恢复、切换候选地址、刷新地址，最后计入失败并提示 */
internal fun PlayerManager.handlePlayerError(error: PlaybackException) {
    NPLogger.e("NERI-Player", "onPlayerError: ${error.errorCodeName}", error)
    if (ignoreStalePlayerError(error)) return

    cancelPlaybackStartupWatchdog(reason = "player_error")
    resetPlaybackRuntimeWatchdog(reason = "player_error")

    if (handlePlayerErrorAsTrackEnd(error)) return
    if (handleServerPlaybackError(error)) return
    val failure = capturePlayerErrorContext(error)
    if (trySwitchCandidateAfterPlayerError(error, failure)) return
    if (tryRefreshUrlAfterPlayerError(error, failure)) return
    handleUnrecoveredPlayerError(error, failure)
}

/** 出错时刻的播放上下文；恢复分支都基于这份快照，避免各分支各读一次得到不同值 */
private class PlayerErrorContext(
    val currentSong: SongItem?,
    val currentUrl: String?,
    val isOfflineCache: Boolean,
    val isLocalFileMissingRecovery: Boolean,
    val shouldInvalidateCache: Boolean,
    val shouldResumeAfterRecovery: Boolean
)

private fun PlayerManager.ignoreStalePlayerError(error: PlaybackException): Boolean {
    if (shouldAcceptPlayerCallback(
            playbackRequestToken,
            loadedMediaRequestToken,
            isPendingMediaLoadActive()
        )
    ) {
        return false
    }
    NPLogger.d(
        "NERI-PlayerManager",
        "Ignoring stale player error during pending media load: requestToken=$playbackRequestToken, loadedToken=$loadedMediaRequestToken, error=${error.errorCodeName}"
    )
    return true
}

private fun PlayerManager.handlePlayerErrorAsTrackEnd(error: PlaybackException): Boolean {
    if (shouldAdvanceAfterStuckTrackEnd(error, resumePlaybackRequested)) {
        NPLogger.w(
            "NERI-PlayerManager",
            "Media3 reported a track that did not end; advance the queue without invalidating cache"
        )
        handleTrackEndedIfNeeded(source = "media3_stuck_playing_not_ending")
        return true
    }
    if (shouldTreatPlaybackFailureAsTrackEnd(error)) {
        NPLogger.d(
            "NERI-PlayerManager",
            "Ignore track-end timeout because playback is no longer requested"
        )
        return true
    }
    return false
}

private fun PlayerManager.capturePlayerErrorContext(error: PlaybackException): PlayerErrorContext {
    val currentSong = _currentSongFlow.value
    val currentUrl = currentMedia.mediaUrl.value
    val isOfflineCache = currentUrl?.startsWith("http://offline.cache/") == true
    val isLocalFileMissingRecovery = shouldRecoverMissingLocalPlayback(
        error = error,
        isLocalSong = currentSong?.let { song -> isLocalSong(song) } == true,
        currentUrl = currentUrl
    )
    if (isLocalFileMissingRecovery) {
        // 迁移完成后旧 file URI 可能在 Media3 打开前才失效，先丢弃桥接
        // 让下一次解析从当前 SAF 快照按文件名重绑定
        currentSong?.let(PlayerDependencies.downloads::invalidateCompletedAudioReference)
    }
    val shouldInvalidateCache =
        shouldInvalidateCacheForPlaybackRecovery(error, isOfflineCache)
    return PlayerErrorContext(
        currentSong = currentSong,
        currentUrl = currentUrl,
        isOfflineCache = isOfflineCache,
        isLocalFileMissingRecovery = isLocalFileMissingRecovery,
        shouldInvalidateCache = shouldInvalidateCache,
        shouldResumeAfterRecovery = resumePlaybackRequested
    )
}

private fun PlayerManager.trySwitchCandidateAfterPlayerError(
    error: PlaybackException,
    failure: PlayerErrorContext
): Boolean {
    return !failure.isLocalFileMissingRecovery &&
        failure.shouldResumeAfterRecovery &&
        trySwitchToNextPlaybackCandidateForRecovery(
            reason = "player_error_${error.errorCodeName}",
            invalidateCurrentCache = failure.shouldInvalidateCache,
            expectedRequestToken = playbackRequestToken
        )
}

private fun PlayerManager.tryRefreshUrlAfterPlayerError(
    error: PlaybackException,
    failure: PlayerErrorContext
): Boolean {
    if (!tryBeginUrlRefreshAfterPlaybackError(error, failure.currentSong, failure.isOfflineCache)) {
        return false
    }
    val youtubeRecoveryStrategy = youtubePlaybackRecoveryStrategyForError(
        error = error,
        song = failure.currentSong,
        isOfflineCache = failure.isOfflineCache
    )
    val cacheKeyToInvalidateBeforeResolve = if (failure.shouldInvalidateCache) {
        currentPlaybackCacheKeyForRecovery()
    } else {
        null
    }
    val shouldBypassRefreshCooldown = (
        pendingSeekPositionOrNull() != null &&
            YouTubeSeekRefreshPolicy.shouldRefreshUrlBeforeSeek(
                failure.currentSong,
                failure.currentUrl
            )
        ) || cacheKeyToInvalidateBeforeResolve != null ||
        failure.isLocalFileMissingRecovery
    val resumePositionMs = pendingSeekPositionOrNull()
        ?: maxOf(
            player.currentPosition.coerceAtLeast(0L),
            playbackPositionFlow.value.coerceAtLeast(0L)
        )
    refreshCurrentSongUrl(
        resumePositionMs = resumePositionMs,
        allowFallback = false,
        reason = "playback_error_${error.errorCodeName}",
        bypassCooldown = shouldBypassRefreshCooldown,
        fallbackSeekPositionMs = resumePositionMs,
        resumePlaybackAfterRefresh = failure.shouldResumeAfterRecovery,
        resumedPlaybackCommandSource = activePlaybackCommandSource,
        youtubeRecoveryStrategy = youtubeRecoveryStrategy,
        cacheKeyToInvalidateBeforeResolve = cacheKeyToInvalidateBeforeResolve,
        allowLocalSongRecovery = failure.isLocalFileMissingRecovery
    )
    return true
}

private fun PlayerManager.handleUnrecoveredPlayerError(
    error: PlaybackException,
    failure: PlayerErrorContext
) {
    consecutivePlayFailures++

    postPlayerEvent(PlayerEvent.ShowError(playerErrorMessage(error, failure.isOfflineCache)))

    if (!resumePlaybackRequested) {
        NPLogger.d(
            "NERI-PlayerManager",
            "ignore playback failure auto-advance because playback is no longer requested"
        )
        return
    }

    if (consecutivePlayFailures >= MAX_CONSECUTIVE_FAILURES) {
        stopPlaybackPreservingQueue(clearMediaUrl = true)
        return
    }

    if (failure.isOfflineCache) {
        pause()
    } else {
        scheduleRecoveryAfterPlayerFailure(error, failure)
    }
}

private fun PlayerManager.playerErrorMessage(
    error: PlaybackException,
    isOfflineCache: Boolean
): String = when {
    isOfflineCache -> {
        NPLogger.w(
            "NERI-Player",
            "Offline cached playback failed, pausing current song and waiting for recovery."
        )
        getLocalizedString(
            CoreCommonR.string.player_playback_failed_with_code,
            error.errorCodeName
        )
    }
    error.cause?.message?.contains("no protocol: null", ignoreCase = true) == true ->
        getLocalizedString(CoreCommonR.string.player_playback_invalid_url)
    error.errorCode ==
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
        getLocalizedString(CoreCommonR.string.player_playback_network_error)
    else ->
        getLocalizedString(
            CoreCommonR.string.player_playback_failed_with_code,
            error.errorCodeName
        )
}

private fun PlayerManager.scheduleRecoveryAfterPlayerFailure(
    error: PlaybackException,
    failure: PlayerErrorContext
) {
    val failedRequestToken = playbackRequestToken
    val failedCommandSource = activePlaybackCommandSource
    val cacheKey = if (shouldInvalidateCacheAfterPlaybackFailure(
            shouldInvalidateCache = failure.shouldInvalidateCache,
            isOfflineCache = failure.isOfflineCache
        )
    ) {
        currentPlaybackCacheKeyForRecovery()
    } else null
    mainScope.launch {
        playbackFailureRecoveryOwner.onPlayerFailure(
            requestToken = failedRequestToken,
            reason = "playback_error_${error.errorCodeName}",
            commandSource = failedCommandSource,
            cacheKeyToInvalidate = cacheKey
        )
    }
}
