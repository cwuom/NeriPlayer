package moe.ouom.neriplayer.core.player.playback

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lyrics.updateExternalBluetoothLyricLine
import moe.ouom.neriplayer.core.player.persistence.scheduleStatePersist
import moe.ouom.neriplayer.core.player.policy.pending.PendingSeekAction
import moe.ouom.neriplayer.core.player.policy.pending.SeekExecutionAction
import moe.ouom.neriplayer.core.player.policy.pending.resolvePendingSeekAction
import moe.ouom.neriplayer.core.player.policy.pending.resolveSeekExecutionAction
import moe.ouom.neriplayer.core.player.resolver.youtube.YouTubeSeekRefreshPolicy
import moe.ouom.neriplayer.core.player.url.stripListenTogetherStreamQualityMetadata
import moe.ouom.neriplayer.core.player.url.youtubePlaybackRecoveryStrategyForSeek
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

internal fun PlayerManager.seekToImpl(
    positionMs: Long,
    commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
) {
    ensureInitialized()
    if (LanPlaybackBinding.route("SEEK", commandSource, position = positionMs / 1000.0)) return
    if (!acceptSeekCommand(commandSource)) return
    val resolvedPositionMs = positionMs.coerceAtLeast(0L)
    playbackAttempt.advancePositionGeneration()
    logSeekRequested(resolvedPositionMs, commandSource)
    if (moe.ouom.neriplayer.core.player.dlna.session.PlayerManagerDlnaAdapter.tryInterceptSeek(
            resolvedPositionMs, commandSource, ::syncSeekOutputs
        )
    ) {
        val currentSong = currentSongFlow.value
        if (currentSong != null) {
            val durationMs = maxOf(
                knownSeekDuration(currentSong),
                playbackProgressOwner.duration.value
            )
            persistLongFormPlaybackProgress(
                song = currentSong,
                positionMs = resolvedPositionMs,
                durationMs = durationMs
            )
            scheduleStatePersist(
                positionMs = resolvedPositionMs,
                shouldResumePlayback = shouldResumePlaybackSnapshot()
            )
        }
        return
    }
    val preparedSeek = preparePlaybackSeek(resolvedPositionMs)
    applyPlaybackSeek(resolvedPositionMs, commandSource, preparedSeek)
    refreshPlaybackUrlAfterSeek(resolvedPositionMs, commandSource, preparedSeek)
}

private fun PlayerManager.logSeekRequested(positionMs: Long, commandSource: PlaybackCommandSource) {
    NPLogger.d(
        "NERI-PlayerManager",
        "seekTo requested: positionMs=$positionMs, source=$commandSource, currentSong=${currentSongFlow.value?.name}, currentUrl=${currentMedia.mediaUrl.value}, stack=[${debugStackHint()}]"
    )
}

private fun PlayerManager.acceptSeekCommand(commandSource: PlaybackCommandSource): Boolean {
    if (!initialized) return false
    return allowsLocalRoomSeek(commandSource)
}

private fun PlayerManager.allowsLocalRoomSeek(commandSource: PlaybackCommandSource): Boolean =
    !shouldBlockLocalRoomControl(commandSource)

private data class PreparedPlaybackSeek(
    val song: SongItem?,
    val durationMs: Long,
    val expeditedYouTubeRecovery: Boolean,
    val executionAction: SeekExecutionAction,
    val pendingAction: PendingSeekAction
)

private fun PlayerManager.preparePlaybackSeek(positionMs: Long): PreparedPlaybackSeek {
    val currentSong = currentSongFlow.value
    val currentUrl = currentMedia.mediaUrl.value
    val currentPositionMs = player.currentPosition
    val knownDurationMs = knownSeekDuration(currentSong)
    val pendingLoadActive = playbackAttempt.isPendingMediaLoadActive()
    val bufferedSeek = canSeekWithinBufferedMedia(
        targetPositionMs = positionMs,
        currentPositionMs = currentPositionMs,
        bufferedPositionMs = player.bufferedPosition,
        playbackState = player.playbackState,
        pendingLoadActive = pendingLoadActive,
        sameMedia = loadedSeekMediaMatches(currentSong, currentUrl)
    )
    val shouldExpediteYouTubeSeekRecovery = !bufferedSeek &&
        YouTubeSeekRefreshPolicy.shouldUseExpeditedRecoveryAfterSeek(
            song = currentSong,
            currentUrl = currentUrl,
            previousPositionMs = currentPositionMs,
            targetPositionMs = positionMs,
            durationMs = knownDurationMs
        )
    val shouldRefreshYouTubeUrlBeforeSeek = !bufferedSeek && shouldRefreshYouTubeUrlForSeek(
        currentSong,
        currentUrl,
        shouldExpediteYouTubeSeekRecovery
    )
    // 正在装载新媒体时交给现有 pending-load 流程，避免替旧媒体启动一条并行刷新
    val seekExecutionAction = resolveSeekExecutionAction(
        pendingLoadActive = pendingLoadActive,
        urlRefreshRequested = shouldRefreshYouTubeUrlBeforeSeek
    )
    rememberYouTubeSeekPosition(
        positionMs,
        shouldRefreshYouTubeUrlBeforeSeek,
        shouldExpediteYouTubeSeekRecovery
    )
    val pendingSeekAction = resolvePendingSeekAction(
        pendingLoadActive = pendingLoadActive,
        requestedPositionMs = positionMs
    )
    applyPendingSeekPosition(pendingSeekAction)
    return PreparedPlaybackSeek(
        song = currentSong,
        durationMs = knownDurationMs,
        expeditedYouTubeRecovery = shouldExpediteYouTubeSeekRecovery,
        executionAction = seekExecutionAction,
        pendingAction = pendingSeekAction
    )
}

private fun PlayerManager.loadedSeekMediaMatches(song: SongItem?, currentUrl: String?): Boolean {
    if (song == null || playbackAttempt.loadedMediaRequestToken != playbackRequestToken || player.playerError != null) return false
    val url = currentUrl?.takeIf { it.isNotBlank() } ?: return false
    val source = player.currentMediaItem?.localConfiguration ?: return false
    return source.uri.toString() == stripListenTogetherStreamQualityMetadata(url)
}

private fun shouldRefreshYouTubeUrlForSeek(
    song: SongItem?,
    currentUrl: String?,
    expeditedRecovery: Boolean
): Boolean {
    if (expeditedRecovery) return true
    return YouTubeSeekRefreshPolicy.shouldRefreshUrlBeforeSeek(song, currentUrl)
}

private fun PlayerManager.knownSeekDuration(song: SongItem?): Long =
    maxOf(player.duration, song?.durationMs ?: 0L).coerceAtLeast(0L)

private fun PlayerManager.rememberYouTubeSeekPosition(
    positionMs: Long,
    refreshUrl: Boolean,
    expeditedRecovery: Boolean
) {
    if (refreshUrl) {
        rememberPendingSeekPosition(positionMs)
        playbackProgressOwner.setExpeditedYouTubeSeekRecoveryPending(expeditedRecovery)
    } else {
        clearPendingSeekPosition()
    }
}

private fun PlayerManager.applyPendingSeekPosition(pendingSeekAction: PendingSeekAction) {
    pendingSeekAction.pendingSeekPositionMs?.let(::rememberPendingSeekPosition)
    playbackAttempt.updatePendingMediaLoadPosition(pendingSeekAction.exposedPositionMs)
}

private fun PlayerManager.applyPlaybackSeek(
    positionMs: Long,
    commandSource: PlaybackCommandSource,
    preparedSeek: PreparedPlaybackSeek
) {
    seekPlayerIfReady(positionMs, preparedSeek.executionAction)
    syncSeekOutputs(positionMs)
    persistLongFormPlaybackProgress(
        song = preparedSeek.song,
        positionMs = positionMs,
        durationMs = preparedSeek.durationMs
    )
    scheduleStatePersist(
        positionMs = preparedSeek.pendingAction.persistPositionMs,
        shouldResumePlayback = shouldResumePlaybackSnapshot()
    )
    emitPlaybackCommand(
        type = "SEEK",
        source = commandSource,
        positionMs = positionMs,
        currentIndex = currentIndex
    )
}

private fun PlayerManager.seekPlayerIfReady(positionMs: Long, action: SeekExecutionAction) {
    if (action.seekPlayerNow) player.seekTo(positionMs)
}

private fun PlayerManager.syncSeekOutputs(positionMs: Long) {
    if (playerPreferences.lyricOutput.lyriconEnabled) {
        LyriconManager.setPosition(positionMs)
    }
    updateExternalBluetoothLyricLine(positionMs)
    playbackStatsOwner.onManualSeek(positionMs)
    playbackStatus.publishPosition(PlaybackStatusWriter.PLAYBACK_CONTROL, positionMs)
}

private fun PlayerManager.refreshPlaybackUrlAfterSeek(
    positionMs: Long,
    commandSource: PlaybackCommandSource,
    preparedSeek: PreparedPlaybackSeek
) {
    if (preparedSeek.executionAction.refreshUrlInBackground) {
        refreshCurrentSongUrl(
            resumePositionMs = positionMs,
            allowFallback = false,
            reason = seekRefreshReason(preparedSeek.expeditedYouTubeRecovery),
            bypassCooldown = true,
            resumePlaybackAfterRefresh = shouldResumePlaybackSnapshot(),
            resumedPlaybackCommandSource = commandSource,
            youtubeRecoveryStrategy = youtubePlaybackRecoveryStrategyForSeek()
        )
    }
}

private fun seekRefreshReason(expedited: Boolean): String =
    if (expedited) "youtube_seek_expedited_url_refresh" else "youtube_seek_url_refresh"
