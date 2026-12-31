@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback.seek

import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.playback.canSeekWithinBufferedMedia
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.policy.pending.PendingSeekAction
import moe.ouom.neriplayer.core.player.policy.pending.SeekExecutionAction
import moe.ouom.neriplayer.core.player.policy.pending.resolvePendingSeekAction
import moe.ouom.neriplayer.core.player.policy.pending.resolveSeekExecutionAction
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.resolver.youtube.YouTubeSeekRefreshPolicy
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.stripListenTogetherStreamQualityMetadata
import moe.ouom.neriplayer.core.player.url.refresh.youtubePlaybackRecoveryStrategyForSeek
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

internal class PlaybackSeek(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val playerPreferences: PlayerPreferencesOwner,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val externalLyricOutput: ExternalLyricOutputOwner,
    private val persistence: PlayerStatePersistence,
    private val dlnaPlayback: DlnaPlaybackBridge,
    private val port: PlaybackSeekPort
) {
    fun seekToImpl(
        positionMs: Long,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ) {
        port.ensureInitialized()
        if (LanPlaybackBinding.route("SEEK", commandSource, position = positionMs / 1000.0)) return
        if (!acceptSeekCommand(commandSource)) return
        val resolvedPositionMs = positionMs.coerceAtLeast(0L)
        playbackAttempt.advancePositionGeneration()
        nowPlaying.currentSong.value?.let { song -> port.moveRetryPosition(song, resolvedPositionMs) }
        logSeekRequested(resolvedPositionMs, commandSource)
        if (dlnaPlayback.tryInterceptSeek(
                resolvedPositionMs, commandSource, ::syncSeekOutputs
            )
        ) {
            val currentSong = nowPlaying.currentSong.value
            if (currentSong != null) {
                val durationMs = maxOf(
                    knownSeekDuration(currentSong),
                    playbackProgressOwner.duration.value
                )
                port.persistLongFormPlaybackProgress(
                    song = currentSong,
                    positionMs = resolvedPositionMs,
                    durationMs = durationMs,
                    source = commandSource
                )
                persistence.scheduleStatePersist(
                    positionMs = resolvedPositionMs,
                    shouldResumePlayback = persistence.shouldResumePlaybackSnapshot()
                )
            }
            return
        }
        val preparedSeek = preparePlaybackSeek(resolvedPositionMs)
        applyPlaybackSeek(resolvedPositionMs, commandSource, preparedSeek)
        refreshPlaybackUrlAfterSeek(resolvedPositionMs, commandSource, preparedSeek)
    }

    private fun logSeekRequested(positionMs: Long, commandSource: PlaybackCommandSource) {
        NPLogger.d(
            "NERI-PlayerManager",
            "seekTo requested: positionMs=$positionMs, source=$commandSource, currentSong=${nowPlaying.currentSong.value?.name}, currentUrl=${playbackLogReference(currentMedia.mediaUrl.value)}, stack=[${port.debugStackHint()}]"
        )
    }

    private fun acceptSeekCommand(commandSource: PlaybackCommandSource): Boolean {
        if (!engine.initialized) return false
        return allowsLocalRoomSeek(commandSource)
    }

    private fun allowsLocalRoomSeek(commandSource: PlaybackCommandSource): Boolean =
        !port.shouldBlockLocalRoomControl(commandSource)

    private data class PreparedPlaybackSeek(
        val song: SongItem?,
        val durationMs: Long,
        val expeditedYouTubeRecovery: Boolean,
        val executionAction: SeekExecutionAction,
        val pendingAction: PendingSeekAction
    )

    private fun preparePlaybackSeek(positionMs: Long): PreparedPlaybackSeek {
        val currentSong = nowPlaying.currentSong.value
        val currentUrl = currentMedia.mediaUrl.value
        val currentPositionMs = engine.player.currentPosition
        val knownDurationMs = knownSeekDuration(currentSong)
        val pendingLoadActive = playbackAttempt.isPendingMediaLoadActive()
        val bufferedSeek = canSeekWithinBufferedMedia(
            targetPositionMs = positionMs,
            currentPositionMs = currentPositionMs,
            bufferedPositionMs = engine.player.bufferedPosition,
            playbackState = engine.player.playbackState,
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

    private fun loadedSeekMediaMatches(song: SongItem?, currentUrl: String?): Boolean {
        if (song == null || playbackAttempt.loadedMediaRequestToken != playbackAttempt.requestToken || engine.player.playerError != null) return false
        val url = currentUrl?.takeIf { it.isNotBlank() } ?: return false
        val source = engine.player.currentMediaItem?.localConfiguration ?: return false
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

    private fun knownSeekDuration(song: SongItem?): Long =
        maxOf(engine.player.duration, song?.durationMs ?: 0L).coerceAtLeast(0L)

    private fun rememberYouTubeSeekPosition(
        positionMs: Long,
        refreshUrl: Boolean,
        expeditedRecovery: Boolean
    ) {
        if (refreshUrl) {
            playbackProgressOwner.rememberPendingSeekPosition(positionMs)
            playbackProgressOwner.setExpeditedYouTubeSeekRecoveryPending(expeditedRecovery)
        } else {
            playbackProgressOwner.clearPendingSeekPosition()
        }
    }

    private fun applyPendingSeekPosition(pendingSeekAction: PendingSeekAction) {
        pendingSeekAction.pendingSeekPositionMs?.let(playbackProgressOwner::rememberPendingSeekPosition)
        playbackAttempt.updatePendingMediaLoadPosition(pendingSeekAction.exposedPositionMs)
    }

    private fun applyPlaybackSeek(
        positionMs: Long,
        commandSource: PlaybackCommandSource,
        preparedSeek: PreparedPlaybackSeek
    ) {
        seekPlayerIfReady(positionMs, preparedSeek.executionAction)
        syncSeekOutputs(positionMs)
        port.persistLongFormPlaybackProgress(
            song = preparedSeek.song,
            positionMs = positionMs,
            durationMs = preparedSeek.durationMs,
            source = commandSource
        )
        persistence.scheduleStatePersist(
            positionMs = preparedSeek.pendingAction.persistPositionMs,
            shouldResumePlayback = persistence.shouldResumePlaybackSnapshot()
        )
        port.emitPlaybackCommand(
            type = "SEEK",
            source = commandSource,
            positionMs = positionMs,
            currentIndex = queueStore.snapshot().currentIndex
        )
    }

    private fun seekPlayerIfReady(positionMs: Long, action: SeekExecutionAction) {
        if (!action.seekPlayerNow) return
        // 直接跳转本身不算播放前进，刷新地址时由新媒体建立基线
        if (!action.refreshUrlInBackground && !playbackAttempt.progressAdvanceReported) {
            playbackAttempt.resetProgressBaseline(positionMs)
        }
        engine.player.seekTo(positionMs)
    }

    private fun syncSeekOutputs(positionMs: Long) {
        if (playerPreferences.lyricOutput.lyriconEnabled) {
            LyriconManager.setPosition(positionMs)
        }
        externalLyricOutput.updateLine(positionMs, fromSeek = true)
        FloatingLyricsOverlayManager.seekLyricClock(positionMs)
        runtimeSession.playbackStatsOwner.onManualSeek(positionMs)
        playbackStatus.publishPosition(PlaybackStatusWriter.PLAYBACK_CONTROL, positionMs)
    }

    private fun refreshPlaybackUrlAfterSeek(
        positionMs: Long,
        commandSource: PlaybackCommandSource,
        preparedSeek: PreparedPlaybackSeek
    ) {
        if (preparedSeek.executionAction.refreshUrlInBackground) {
            port.refreshCurrentSongUrl(
                resumePositionMs = positionMs,
                allowFallback = false,
                reason = seekRefreshReason(preparedSeek.expeditedYouTubeRecovery),
                bypassCooldown = true,
                resumePlaybackAfterRefresh = persistence.shouldResumePlaybackSnapshot(),
                resumedPlaybackCommandSource = commandSource,
                youtubeRecoveryStrategy = youtubePlaybackRecoveryStrategyForSeek()
            )
        }
    }

    private fun seekRefreshReason(expedited: Boolean): String =
        if (expedited) "youtube_seek_expedited_url_refresh" else "youtube_seek_url_refresh"
}

internal interface PlaybackSeekPort {
    fun ensureInitialized()
    fun shouldBlockLocalRoomControl(commandSource: PlaybackCommandSource): Boolean
    fun debugStackHint(): String
    fun moveRetryPosition(song: SongItem, positionMs: Long)
    fun persistLongFormPlaybackProgress(song: SongItem?, positionMs: Long, durationMs: Long, source: PlaybackCommandSource)
    fun emitPlaybackCommand(type: String, source: PlaybackCommandSource, queue: List<SongItem>? = null, currentIndex: Int? = null, positionMs: Long? = null, shouldPlay: Boolean? = null)
    fun refreshCurrentSongUrl(resumePositionMs: Long, allowFallback: Boolean, reason: String, bypassCooldown: Boolean, resumePlaybackAfterRefresh: Boolean, resumedPlaybackCommandSource: PlaybackCommandSource?, youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy?)
}
