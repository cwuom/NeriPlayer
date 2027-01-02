@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback

import android.app.Application
import android.media.AudioManager
import android.os.SystemClock
import kotlinx.coroutines.isActive
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.STATE_PERSIST_INTERVAL_MS
import moe.ouom.neriplayer.core.player.audio.output.mediaOutputForLog
import moe.ouom.neriplayer.core.player.audio.wake.PlaybackTransitionWakeLock
import moe.ouom.neriplayer.core.player.debug.playbackStateName
import moe.ouom.neriplayer.core.player.host.PlayerFeedback
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.seek.PlaybackSeek
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_PROGRESS_BACKGROUND_UPDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_PROGRESS_INTERACTIVE_UPDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_PROGRESS_STATS_UPDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.player.policy.progress.resolvePlaybackProgressUpdateIntervalMs
import moe.ouom.neriplayer.core.player.policy.progress.resolveProgressIntervalWithLyricBoundary
import moe.ouom.neriplayer.core.player.policy.progress.shouldRunPlaybackProgressUpdates
import moe.ouom.neriplayer.core.player.policy.progress.steadyBackgroundProgressIntervalMs
import moe.ouom.neriplayer.core.player.policy.skip.BiliSkipSegmentSource
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.presentation.skip.resolveBiliSkipSegmentPromptMessageRes
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackStatePersistClock
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.core.player.watchdog.PlaybackProgressTicker
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.server.fixedTimeMs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

internal class PlaybackProgressUpdates(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val playerPreferences: PlayerPreferencesOwner,
    private val queueStore: PlayerQueueStateStore,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val statePersistence: PlayerStatePersistence,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val playbackStartupWatchdog: PlaybackStartupWatchdog,
    private val playbackRuntimeWatchdog: PlaybackRuntimeWatchdog,
    private val playbackProgressTicker: PlaybackProgressTicker,
    private val urlRefresh: PlaybackUrlRefreshState,
    private val externalLyricOutput: ExternalLyricOutputOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val statePersistClock: PlaybackStatePersistClock,
    private val seek: PlaybackSeek
) {
    private val currentPlaylist get() = queueStore.snapshot().playlist
    private val currentIndex get() = queueStore.snapshot().currentIndex
    private val currentSongFlow get() = nowPlaying.currentSong
    private val playbackPositionFlow get() = playbackStatus.positionMs
    private val playbackDurationFlow get() = playbackProgressOwner.duration
    private val player get() = engine.player
    private val initialized get() = engine.initialized
    private val application get() = engine.application
    private val mainScope get() = runtimeSession.mainScope
    private val playbackRequestToken get() = playbackAttempt.requestToken
    private val playbackStatsOwner get() = runtimeSession.playbackStatsOwner
    private val playbackSoundConfig get() = runtimeSession.playbackSoundOwner.config
    private val interactiveNowPlayingVisible get() = engine.interactiveNowPlayingVisible

    fun updateInteractiveNowPlayingVisible(visible: Boolean) {
        if (interactiveNowPlayingVisible == visible) return
        engine.updateInteractiveNowPlayingVisible(visible)
        if (visible) playbackProgressTicker.requestRefresh()
    }

    private fun shouldStartProgressUpdatesNow(): Boolean {
        if (!initialized || !engine.isPlayerInitialized()) return false
        if (isProgressJobRunning()) {
            playbackProgressTicker.requestRefresh()
            return false
        }
        return shouldRunPlaybackProgressUpdates(
            initialized = initialized,
            pendingMediaLoad = playbackAttempt.isPendingMediaLoadActive(),
            hasMediaItem = hasProgressMediaItem(),
            isPlaying = player.isPlaying,
            playWhenReady = player.playWhenReady
        )
    }

    private fun isProgressJobRunning(): Boolean =
        playbackProgressTicker.isRunning()

    private fun hasProgressMediaItem(): Boolean = player.currentMediaItem != null

    fun startProgressUpdates() {
        if (!shouldStartProgressUpdatesNow()) return
        NPLogger.d(
            "NERI-PlayerManager",
            "startProgressUpdates: currentSong=${currentSongNameForProgressLog()}, playbackState=${playbackStateName(player.playbackState)}"
        )
        playbackProgressOwner.resetStatsClock()
        playbackProgressTicker.start(mainScope) {
            while (isActive && initialized && engine.isPlayerInitialized()) {
                val positionMs = runProgressUpdateTick()
                playbackProgressTicker.awaitNext(progressUpdateIntervalMs(positionMs))
            }
        }
    }

    private fun progressUpdateIntervalMs(positionMs: Long?): Long {
        val advanced = playbackAttempt.progressAdvanceReported
        if (!advanced && !player.isPlaying) return PLAYBACK_PROGRESS_INTERACTIVE_UPDATE_INTERVAL_MS
        val interactive = interactiveNowPlayingVisible
        val timedLyrics = advanced && !interactive && externalLyricOutput.isRealtimeCadenceActive()
        val base = resolvePlaybackProgressUpdateIntervalMs(advanced, interactive, timedLyrics)
        if (base == PLAYBACK_PROGRESS_BACKGROUND_UPDATE_INTERVAL_MS) return backgroundIntervalMs(positionMs)
        return resolveProgressIntervalWithLyricBoundary(base, interactive) {
            externalLyricOutput.lyricBoundaryProgressIntervalMs(positionMs)
        }
    }

    private fun backgroundIntervalMs(positionMs: Long?): Long {
        if (positionMs == null || !player.isPlaying || runtimeSession.usbExclusiveLivenessOwner.appInForeground) {
            return PLAYBACK_PROGRESS_BACKGROUND_UPDATE_INTERVAL_MS
        }
        if (needsRegularProgress()) return PLAYBACK_PROGRESS_BACKGROUND_UPDATE_INTERVAL_MS
        return steadyBackgroundProgressIntervalMs(positionMs, playbackDurationFlow.value, playbackSoundConfig.speed)
    }

    private fun needsRegularProgress(): Boolean {
        val song = currentSongFlow.value ?: return true
        return playbackProgressOwner.pendingSeekPositionOrNull() != null ||
            playerPreferences.lyricOutput.lyriconEnabled || listenTogetherGate.isActive() ||
            PlaybackMediaItemFactory.isBiliSource(song)
    }

    private fun runProgressUpdateTick(): Long? {
        val actualMs = readProgressPosition() ?: return null
        // 拖动时可以先显示目标位置，卡顿判断只能使用播放器实际走过的位置
        val positionMs = playbackProgressOwner.resolveDisplayedPosition(actualMs)
        publishProgressPosition(positionMs, actualMs)
        return positionMs
    }

    private fun readProgressPosition(): Long? =
        try {
            player.currentPosition.coerceAtLeast(0L)
        } catch (error: Throwable) {
            logProgressReadFailure(error)
            null
        }

    private fun logProgressReadFailure(error: Throwable) {
        NPLogger.w("NERI-PlayerManager", "progress update read failed for ${currentSongNameForProgressLog()}", error)
    }

    private fun publishProgressPosition(positionMs: Long, actualMs: Long) {
        playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, positionMs)
        reportFirstProgressAdvanceIfNeeded(actualMs)
        reportRuntimeProgressIfAdvanced(actualMs)
        val durationMs = readProgressDuration()
        if (applyProgressAutoSkipIfNeeded(positionMs, durationMs)) return
        updateLyriconProgressIfEnabled(positionMs, durationMs)
        externalLyricOutput.updateLine(positionMs)
        maybePersistPlaybackProgress(positionMs)
        maybePersistLongFormPlaybackProgress(positionMs)
        maybeReportProgressStats(positionMs)
    }

    private fun reportFirstProgressAdvanceIfNeeded(actualMs: Long) {
        if (playbackAttempt.progressAdvanceReported) return
        // 缓冲时报告的还是请求的位置，真正播起来才知道落在哪里
        if (player.isPlaying) playbackAttempt.lowerProgressBaseline(actualMs)
        reportFirstProgressAdvanceIfDetected(actualMs)
    }

    private fun reportFirstProgressAdvanceIfDetected(actualMs: Long) {
        if (!playbackStartupWatchdog.isPlaybackActuallyAdvancing(actualMs)) return
        NPLogger.i(
            "NERI-PlayerManager",
            "playback position started advancing: token=$playbackRequestToken, song=${currentSongNameForProgressLog()}, positionMs=$actualMs, " +
                mediaOutput()
        )
        playbackAttempt.markProgressAdvanceReported()
        playbackStartupWatchdog.resetRecoveryAttempts()
        // 解析成功不代表能解码，只有真正出声才结束连续失败计数
        playbackAttempt.resetPlayFailures()
        urlRefresh.resetHttpErrorRefresh()
        playbackStartupWatchdog.cancel(reason = "position_advanced")
        PlaybackTransitionWakeLock.release(playbackRequestToken, "position_advanced")
        playbackStatsOwner.onPlayingChanged(true, "progress_position_advanced", writesEnabled = initialized)
    }

    private fun mediaOutput(): String = mediaOutputForLog(
        { application.getSystemService(AudioManager::class.java) },
        runtimeSession.audioOutputRouteMonitor?.mediaRoute()?.devices
    )

    private fun reportRuntimeProgressIfAdvanced(actualMs: Long) {
        if (!playbackAttempt.progressAdvanceReported) return
        playbackRuntimeWatchdog.recordProgress(actualMs)
        playbackRuntimeWatchdog.schedule(reason = "progress_tick")
    }

    private fun readProgressDuration(): Long {
        val durationMs = currentSongFlow.value.fixedTimeMs(readPlayerDurationOrFallback())
        if (durationMs > 0L) playbackProgressOwner.setDuration(durationMs)
        return durationMs
    }

    private fun readPlayerDurationOrFallback(): Long =
        try {
            player.duration.coerceAtLeast(0L)
        } catch (_: Throwable) {
            playbackDurationFlow.value
        }

    private fun applyProgressAutoSkipIfNeeded(positionMs: Long, durationMs: Long): Boolean {
        val skip = playbackAutoSkipPolicy.resolve(
            song = currentSongFlow.value,
            positionMs = positionMs,
            durationMs = durationMs,
            listenTogetherActive = listenTogetherGate.isActive()
        ) ?: return false
        applyPlaybackAutoSkip(skip, positionMs)
        return true
    }

    private fun updateLyriconProgressIfEnabled(positionMs: Long, durationMs: Long) {
        if (!playerPreferences.lyricOutput.lyriconEnabled) return
        // 与高级歌词同源: 进度环原始媒体位置, 显示 lead 在 LyriconManager 内处理
        LyriconManager.updatePlaybackProgress(
            positionMs = positionMs,
            durationMs = durationMs,
            speed = playbackSoundConfig.speed,
        )
    }

    private fun maybeReportProgressStats(positionMs: Long) {
        if (!playbackProgressOwner.shouldRecordStats(PLAYBACK_PROGRESS_STATS_UPDATE_INTERVAL_MS)) return
        reportProgressStats(positionMs)
    }

    private fun reportProgressStats(positionMs: Long) {
        if (playbackStatsOwner.onProgress(positionMs, writesEnabled = initialized)) {
            markTrackEndHandledForStatsFallback()
        }
        maybePersistPlaybackStatsProgress()
    }

    private fun markTrackEndHandledForStatsFallback() {
        playbackAttempt.markTrackEndHandledForStatsFallback(
            mediaId = runCatching { player.currentMediaItem?.mediaId }.getOrNull(),
            fallbackSongKey = currentSongFlow.value?.stableKey()
        )
    }

    fun stopProgressUpdatesImpl() {
        if (playbackProgressTicker.isRunning()) {
            NPLogger.d(
                "NERI-PlayerManager",
                "stopProgressUpdates: currentSong=${currentSongFlow.value?.name}, currentPosition=${playbackPositionFlow.value}"
            )
        }
        playbackProgressTicker.stop()
        playbackRuntimeWatchdog.reset(reason = "progress_updates_stopped")
    }

    private fun applyPlaybackAutoSkip(skip: PlaybackAutoSkipDecision, positionMs: Long) {
        NPLogger.d(skip.logTag, "${skip.logAction}: from=${positionMs}ms, to=${skip.positionMs}ms")
        showPlaybackAutoSkipPrompt(skip.source)
        seek.seekToImpl(positionMs = skip.positionMs, commandSource = PlaybackCommandSource.LOCAL_SAFETY)
        AudioPlayerService.refreshPlaybackWidgetAfterSeekFromActiveService(reason = skip.widgetReason)
    }

    private fun showPlaybackAutoSkipPrompt(source: BiliSkipSegmentSource) {
        resolveBiliSkipSegmentPromptMessageRes(
            promptsEnabled = playerPreferences.behavior.biliSkipSegmentPromptEnabled,
            source = source
        )?.let { messageRes ->
            PlayerFeedback.showToast(context = application, message = localizedPlaybackString(application, messageRes))
        }
    }

    private fun maybePersistPlaybackProgress(positionMs: Long) {
        if (currentPlaylist.isEmpty()) return
        if (!statePersistence.shouldResumePlaybackSnapshot()) return
        val now = SystemClock.elapsedRealtime()
        if (!statePersistClock.tryStartPeriodicPersist(now, STATE_PERSIST_INTERVAL_MS)) return
        NPLogger.d(
            "NERI-PlayerManager",
            "maybePersistPlaybackProgress(): positionMs=$positionMs, queueSize=${currentPlaylist.size}, currentIndex=$currentIndex, song=${currentSongFlow.value?.name}"
        )
        statePersistence.scheduleStatePersist(positionMs = positionMs, shouldResumePlayback = true)
    }

    private fun maybePersistLongFormPlaybackProgress(positionMs: Long) {
        playbackProgressOwner.persistPeriodicLongFormProgress(positionMs, STATE_PERSIST_INTERVAL_MS)
    }

    private fun maybePersistPlaybackStatsProgress() {
        playbackStatsOwner.flushPeriodic(writesEnabled = initialized)
    }

    private fun currentSongNameForProgressLog(): String? = currentSongFlow.value?.name
}

private val playbackAutoSkipPolicy = PlaybackAutoSkipPolicy(BiliPlaybackAutoSkipTargets)

internal fun localizedPlaybackString(application: Application, resId: Int, formatArgs: Array<out Any> = emptyArray()): String {
    val context = LanguageManager.applyLanguage(application)
    return context.getString(resId, *formatArgs)
}
