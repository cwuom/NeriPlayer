package moe.ouom.neriplayer.core.player.playback.start.stage

import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.MAX_CONSECUTIVE_FAILURES
import moe.ouom.neriplayer.core.player.host.PlayerFeedback
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.localizedPlaybackString
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartTransportPort
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

/** 起播的第一步：这首歌现在能不能放，从哪里开始放 */
internal class PlaybackStartAdmission(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val playerPreferences: PlayerPreferencesOwner,
    private val queueStore: PlayerQueueStateStore,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val urlRefresh: PlaybackUrlRefreshState,
    private val transportPort: SongPlaybackStartTransportPort,
) {
    /** 队列里没有这一首、接连失败太多次，或者改由房间来放时为空 */
    fun songAt(index: Int, commandSource: PlaybackCommandSource): SongItem? {
        val song = queueStore.snapshot().playlist.getOrNull(index)
        if (song == null) {
            NPLogger.w("NERI-Player", "playAtIndex called with invalid index: $index")
            return null
        }
        if (playbackAttempt.consecutivePlayFailures >= MAX_CONSECUTIVE_FAILURES) {
            stopAfterFailures()
            return null
        }
        return song.takeUnless { LanPlaybackBinding.playExternal(it, commandSource) }
    }

    private fun stopAfterFailures() {
        NPLogger.e(
            "NERI-PlayerManager",
            "Too many consecutive playback failures: ${playbackAttempt.consecutivePlayFailures}"
        )
        runtimeSession.mainScope.launch {
            PlayerFeedback.showToast(
                context = engine.application,
                message = localizedPlaybackString(engine.application, CoreCommonR.string.toast_playback_stopped)
            )
        }
        transportPort.stopPlaybackPreservingQueue(clearMediaUrl = true)
    }

    fun startPosition(song: SongItem, requestedPositionMs: Long, allowRememberedPosition: Boolean): Long {
        urlRefresh.clearServerRecoveryPosition()
        return playbackProgressOwner.resolveRememberedStartPosition(
            song = song,
            requestedPositionMs = requestedPositionMs,
            allowRememberedPosition = allowRememberedPosition
        )
    }

    /** 独占 USB 输出正在出声时，换歌要先把旧的淡出去 */
    fun needsUsbTransitionProtection(): Boolean = playerPreferences.output.usbExclusivePlaybackEnabled &&
        (engine.player.isPlaying || engine.player.playWhenReady)
}
