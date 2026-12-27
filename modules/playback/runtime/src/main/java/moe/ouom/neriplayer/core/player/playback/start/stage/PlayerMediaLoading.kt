@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback.start.stage

import androidx.media3.common.MediaItem
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.playback.PlaybackProgressUpdates
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.playback.start.ManagedPlaybackStart
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.policy.pending.PendingMediaLoadEntryAction
import moe.ouom.neriplayer.core.player.policy.pending.resolvePendingMediaLoadEntryAction
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog

/** 找地址期间播放器先停下，界面停在将要开始的位置上 */
internal class PendingMediaLoad(
    private val engine: PlayerEngineHandles,
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackVolume: PlaybackVolumeOwner,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val playbackStartupWatchdog: PlaybackStartupWatchdog,
    private val playbackRuntimeWatchdog: PlaybackRuntimeWatchdog,
    private val playbackCandidates: PlaybackCandidateFailover,
    private val progressUpdates: PlaybackProgressUpdates,
) {
    fun enter(requestedPositionMs: Long) {
        val action = resolvePendingMediaLoadEntryAction(requestedPositionMs)
        playbackStartupWatchdog.cancel(reason = "pending_media_load")
        playbackRuntimeWatchdog.reset(reason = "pending_media_load")
        playbackCandidates.clear()
        playbackAttempt.beginMediaLoad(action.positionMs)
        if (action.stopProgressUpdates) progressUpdates.stopProgressUpdatesImpl()
        playbackVolume.cancelVolumeFade(resetToFull = true)
        emptyPlayer(action)
        playbackStatus.publishPlaying(PlaybackStatusWriter.PLAYBACK_CONTROL, action.isPlaying)
        nowPlaying.publishPlayWhenReady(action.playWhenReady)
        nowPlaying.publishPlayerPlaybackState(action.playbackState)
        playbackStatus.publishPosition(PlaybackStatusWriter.PLAYBACK_CONTROL, action.positionMs)
    }

    private fun emptyPlayer(action: PendingMediaLoadEntryAction) {
        if (action.stopPlayer) runCatching { engine.player.stop() }
        if (action.clearMediaItems) runCatching { engine.player.clearMediaItems() }
    }
}

/** 把找到的地址交给播放器，按用户最后的意思开始播放或停在开头 */
internal class PlayerMediaLoader(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackStartupWatchdog: PlaybackStartupWatchdog,
    private val managedStart: ManagedPlaybackStart,
    private val progressUpdates: PlaybackProgressUpdates,
) {
    private val player get() = engine.player

    fun load(request: PlaybackStartRequest, mediaItem: MediaItem, url: String, onPlaybackStarted: () -> Unit) {
        val startPlan = request.startPlanOverride ?: managedStart.resolveCurrentPlaybackStartPlan(
            useTrackTransitionFade = request.useTrackTransitionFade,
            useUsbTransitionProtection = request.useUsbTransitionProtection,
            forceStartupProtectionFade = request.forceStartupProtectionFade && request.resumePositionMs > 0L
        )
        managedStart.preparePlayerForManagedStart(startPlan)
        playbackAttempt.resetTrackEndDeduplication()
        runtimeSession.playbackTransportOwner.applyWakeModeForUrl(url)
        player.setMediaItem(mediaItem)
        playbackAttempt.markMediaLoaded(request.requestToken)
        managedStart.syncExoRepeatMode()
        val startPositionMs = playbackProgressOwner.pendingSeekPositionOrNull() ?: request.resumePositionMs
        if (startPositionMs > 0L) {
            player.seekTo(startPositionMs)
            playbackStatus.publishPosition(PlaybackStatusWriter.PLAYBACK_CONTROL, startPositionMs)
        }
        playbackAttempt.resetProgressBaseline(startPositionMs)
        playbackProgressOwner.clearPendingSeekPosition()
        player.prepare()
        val autoPlay = playbackResume.resumeRequested
        NPLogger.d(
            "NERI-PlayerManager",
            "player prepare: token=${request.requestToken}, startPositionMs=$startPositionMs, autoPlay=$autoPlay"
        )
        if (autoPlay) {
            managedStart.startPlayerPlaybackWithFade(startPlan)
            progressUpdates.startProgressUpdates()
            playbackStartupWatchdog.schedule(reason = "media_resolved")
            onPlaybackStarted()
        } else {
            player.playWhenReady = false
            player.pause()
        }
    }
}
