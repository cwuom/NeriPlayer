package moe.ouom.neriplayer.core.player.lifecycle.engine

import androidx.media3.common.PlaybackException
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.MAX_CONSECUTIVE_FAILURES
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.playback.PlaybackFailureRecoveryOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.resolver.youtube.YouTubeSeekRefreshPolicy
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.playbackAudioDescription
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefresher
import moe.ouom.neriplayer.core.player.url.ServerPlayback
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.refresh.rejectedUrlOf
import moe.ouom.neriplayer.core.player.url.refresh.shouldAdvanceAfterStuckTrackEnd
import moe.ouom.neriplayer.core.player.url.refresh.shouldInvalidateCacheAfterPlaybackFailure
import moe.ouom.neriplayer.core.player.url.refresh.shouldInvalidateCacheForPlaybackRecovery
import moe.ouom.neriplayer.core.player.url.refresh.shouldRecoverMissingLocalPlayback
import moe.ouom.neriplayer.core.player.url.refresh.shouldTreatPlaybackFailureAsTrackEnd
import moe.ouom.neriplayer.core.player.url.refresh.youtubePlaybackRecoveryStrategyForError
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlayerEvent

internal class PlaybackPlayerErrorHandling(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val playbackStartupWatchdog: PlaybackStartupWatchdog,
    private val playbackRuntimeWatchdog: PlaybackRuntimeWatchdog,
    private val playbackCandidates: PlaybackCandidateFailover,
    private val serverPlayback: ServerPlayback,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val urlRefresher: PlaybackUrlRefresher,
    private val urlCache: PlaybackUrlCache,
    private val playbackFailureRecoveryOwner: PlaybackFailureRecoveryOwner,
    private val downloads: () -> PlayerDownloadAccess,
    private val events: PlaybackUrlEventsPort,
    private val port: PlaybackPlayerErrorPort
) {
    /** 按顺序尝试：丢弃过期回调、卸载回退、当作曲目结束、服务端恢复、切换候选地址、刷新地址，最后计入失败并提示 */
    internal fun handlePlayerError(error: PlaybackException) {
        NPLogger.e(
            "NERI-Player",
            "onPlayerError: ${error.errorCodeName}, id=${nowPlaying.currentSong.value?.id}, token=${playbackAttempt.requestToken}, " +
                "audio=${playbackAudioDescription(currentMedia.audioInfo.value)}, positionMs=${playbackStatus.positionMs.value}, " +
                "url=${playbackLogReference(currentMedia.mediaUrl.value)}",
            error
        )
        if (ignoreStalePlayerError(error)) return

        playbackStartupWatchdog.cancel(reason = "player_error")
        playbackRuntimeWatchdog.reset(reason = "player_error")

        if (engine.isPlayerInitialized() && engine.systemAudioOffload.retryAsPcm(error, engine.player)) {
            if (engine.player.playWhenReady) playbackStartupWatchdog.schedule("offload_error_fallback")
            return
        }
        if (handlePlayerErrorAsTrackEnd(error)) return
        if (serverPlayback.handleServerPlaybackError(error)) return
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

    private fun ignoreStalePlayerError(error: PlaybackException): Boolean {
        if (playbackAttempt.acceptsPlayerCallback()) {
            return false
        }
        NPLogger.d(
            "NERI-PlayerManager",
            "Ignoring stale player error during pending media load: requestToken=${playbackAttempt.requestToken}, loadedToken=${playbackAttempt.loadedMediaRequestToken}, error=${error.errorCodeName}"
        )
        return true
    }

    private fun handlePlayerErrorAsTrackEnd(error: PlaybackException): Boolean {
        if (shouldAdvanceAfterStuckTrackEnd(error, playbackResume.resumeRequested)) {
            NPLogger.w(
                "NERI-PlayerManager",
                "Media3 reported a track that did not end; advance the queue without invalidating cache"
            )
            port.handleTrackEndedIfNeeded(source = "media3_stuck_playing_not_ending")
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

    private fun capturePlayerErrorContext(error: PlaybackException): PlayerErrorContext {
        val currentSong = nowPlaying.currentSong.value
        val currentUrl = currentMedia.mediaUrl.value
        val isOfflineCache = currentUrl?.startsWith("http://offline.cache/") == true
        val isLocalFileMissingRecovery = shouldRecoverMissingLocalPlayback(
            error = error,
            isLocalSong = currentSong?.let { song -> LocalSongSupport.isLocalSong(song, engine.application) } == true,
            currentUrl = currentUrl,
            missingReferenceFailure = { downloads().isMissingReferenceFailure(it) }
        )
        if (isLocalFileMissingRecovery) {
            // 迁移完成后旧 file URI 可能在 Media3 打开前才失效，先丢弃桥接
            // 让下一次解析从当前 SAF 快照按文件名重绑定
            currentSong?.let(downloads()::invalidateCompletedAudioReference)
        }
        val shouldInvalidateCache =
            shouldInvalidateCacheForPlaybackRecovery(error, isOfflineCache)
        return PlayerErrorContext(
            currentSong = currentSong,
            currentUrl = currentUrl,
            isOfflineCache = isOfflineCache,
            isLocalFileMissingRecovery = isLocalFileMissingRecovery,
            shouldInvalidateCache = shouldInvalidateCache,
            shouldResumeAfterRecovery = playbackResume.resumeRequested
        )
    }

    private fun trySwitchCandidateAfterPlayerError(
        error: PlaybackException,
        failure: PlayerErrorContext
    ): Boolean {
        return !failure.isLocalFileMissingRecovery &&
            failure.shouldResumeAfterRecovery &&
            playbackCandidates.trySwitchToNext(
                reason = "player_error_${error.errorCodeName}",
                invalidateCurrentCache = failure.shouldInvalidateCache,
                expectedRequestToken = playbackAttempt.requestToken
            )
    }

    private fun tryRefreshUrlAfterPlayerError(
        error: PlaybackException,
        failure: PlayerErrorContext
    ): Boolean {
        if (!urlRefresher.tryBeginUrlRefreshAfterPlaybackError(error, failure.currentSong, failure.isOfflineCache)) {
            return false
        }
        val youtubeRecoveryStrategy = youtubePlaybackRecoveryStrategyForError(
            error = error,
            song = failure.currentSong,
            isOfflineCache = failure.isOfflineCache
        )
        val cacheKeyToInvalidateBeforeResolve = if (failure.shouldInvalidateCache) {
            urlCache.currentPlaybackCacheKeyForRecovery()
        } else {
            null
        }
        val shouldBypassRefreshCooldown = (
            playbackProgressOwner.pendingSeekPositionOrNull() != null &&
                YouTubeSeekRefreshPolicy.shouldRefreshUrlBeforeSeek(
                    failure.currentSong,
                    failure.currentUrl
                )
            ) || cacheKeyToInvalidateBeforeResolve != null ||
            failure.isLocalFileMissingRecovery
        val resumePositionMs = playbackProgressOwner.pendingSeekPositionOrNull()
            ?: maxOf(
                engine.player.currentPosition.coerceAtLeast(0L),
                playbackStatus.positionMs.value.coerceAtLeast(0L)
            )
        urlRefresher.refreshCurrentSongUrlImpl(
            resumePositionMs = resumePositionMs,
            allowFallback = false,
            reason = "playback_error_${error.errorCodeName}",
            bypassCooldown = shouldBypassRefreshCooldown,
            fallbackSeekPositionMs = resumePositionMs,
            resumePlaybackAfterRefresh = failure.shouldResumeAfterRecovery,
            resumedPlaybackCommandSource = playbackAttempt.commandSource,
            youtubeRecoveryStrategy = youtubeRecoveryStrategy,
            cacheKeyToInvalidateBeforeResolve = cacheKeyToInvalidateBeforeResolve,
            allowLocalSongRecovery = failure.isLocalFileMissingRecovery,
            rejected = rejectedUrlOf(error, failure.currentUrl)
        )
        return true
    }

    private fun handleUnrecoveredPlayerError(
        error: PlaybackException,
        failure: PlayerErrorContext
    ) {
        playbackAttempt.recordPlayFailure()
        NPLogger.w(
            "NERI-PlayerManager",
            "playback error not recovered: code=${error.errorCodeName}, failures=${playbackAttempt.consecutivePlayFailures}/$MAX_CONSECUTIVE_FAILURES, " +
                "offlineCache=${failure.isOfflineCache}, localFileMissing=${failure.isLocalFileMissingRecovery}, invalidateCache=${failure.shouldInvalidateCache}"
        )

        events.postPlayerEvent(PlayerEvent.ShowError(playerErrorMessage(error, failure.isOfflineCache)))

        if (!playbackResume.resumeRequested) {
            NPLogger.d(
                "NERI-PlayerManager",
                "ignore playback failure auto-advance because playback is no longer requested"
            )
            return
        }

        if (playbackAttempt.consecutivePlayFailures >= MAX_CONSECUTIVE_FAILURES) {
            port.stopPlaybackPreservingQueue(clearMediaUrl = true)
            return
        }

        if (failure.isOfflineCache) {
            port.pause()
        } else {
            scheduleRecoveryAfterPlayerFailure(error, failure)
        }
    }

    private fun playerErrorMessage(
        error: PlaybackException,
        isOfflineCache: Boolean
    ): String = when {
        isOfflineCache -> {
            NPLogger.w(
                "NERI-Player",
                "Offline cached playback failed, pausing current song and waiting for recovery."
            )
            events.getLocalizedString(
                CoreCommonR.string.player_playback_failed_with_code,
                error.errorCodeName
            )
        }
        error.cause?.message?.contains("no protocol: null", ignoreCase = true) == true ->
            events.getLocalizedString(CoreCommonR.string.player_playback_invalid_url)
        error.errorCode ==
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
            events.getLocalizedString(CoreCommonR.string.player_playback_network_error)
        else ->
            events.getLocalizedString(
                CoreCommonR.string.player_playback_failed_with_code,
                error.errorCodeName
            )
    }

    private fun scheduleRecoveryAfterPlayerFailure(
        error: PlaybackException,
        failure: PlayerErrorContext
    ) {
        val failedRequestToken = playbackAttempt.requestToken
        val failedCommandSource = playbackAttempt.commandSource
        val cacheKey = if (shouldInvalidateCacheAfterPlaybackFailure(
                shouldInvalidateCache = failure.shouldInvalidateCache,
                isOfflineCache = failure.isOfflineCache
            )
        ) {
            urlCache.currentPlaybackCacheKeyForRecovery()
        } else null
        runtimeSession.mainScope.launch {
            playbackFailureRecoveryOwner.onPlayerFailure(
                requestToken = failedRequestToken,
                reason = "playback_error_${error.errorCodeName}",
                commandSource = failedCommandSource,
                cacheKeyToInvalidate = cacheKey
            )
        }
    }
}

internal interface PlaybackPlayerErrorPort {
    fun handleTrackEndedIfNeeded(source: String)
    fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean)
    fun pause()
}
