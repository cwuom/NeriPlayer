@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.lifecycle

import androidx.media3.common.Player
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.audio.focus.StartupAudioFocusController
import moe.ouom.neriplayer.core.player.audio.live.LiveSound
import moe.ouom.neriplayer.core.player.audio.reactive.AudioReactive
import moe.ouom.neriplayer.core.player.debug.debugStackHint
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.network.PlaybackNetworkResumeOwner
import moe.ouom.neriplayer.core.player.persistence.PlaybackStatePersistenceSnapshot
import moe.ouom.neriplayer.core.player.persistence.PlaybackStateWriter
import moe.ouom.neriplayer.core.player.playback.PlaybackProgressUpdates
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.persistence.PlaybackStatePersistenceCoordinator
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.state.LocalPlaylistsMirror
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import moe.ouom.neriplayer.core.player.usb.system.UsbExclusiveSystemSoundGuard
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

internal class PlayerRelease(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val playerPreferences: PlayerPreferencesOwner,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackVolume: PlaybackVolumeOwner,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val localPlaylists: LocalPlaylistsMirror,
    private val externalLyricOutput: ExternalLyricOutputOwner,
    private val progressUpdates: PlaybackProgressUpdates,
    private val statePersistenceCoordinator: PlaybackStatePersistenceCoordinator<PlaybackStatePersistenceSnapshot>,
    private val statePersistenceWriter: PlaybackStateWriter,
    private val urlRefresh: PlaybackUrlRefreshState,
    private val playbackStartupWatchdog: PlaybackStartupWatchdog,
    private val playbackRuntimeWatchdog: PlaybackRuntimeWatchdog,
    private val playbackCandidates: PlaybackCandidateFailover,
    private val genericUrlPrefetch: GenericUrlPrefetchOwner,
    private val port: PlayerReleasePort
) {
    fun releaseImpl() {
        urlRefresh.clearServerRecoveryPosition()
        if (!engine.initialized) {
            NPLogger.d("NERI-PlayerManager", "release(): ignored because manager is already released")
            return
        }
        logPlaybackReleaseBegin()
        statePersistenceCoordinator.close()
        statePersistenceWriter.invalidate()
        urlRefresh.cancelInFlight()
        playbackResume.clearRestored()
        try {
            preparePlaybackRelease()
            stopPlaybackForRelease()
            releaseUsbSessionsAndJobs()
            releaseMediaJobsAndLyrics()
            releasePlayerEngine()
            runtimeSession.releaseScopes()
            clearPlaybackStateAfterRelease()
            NPLogger.d("NERI-PlayerManager", "release(): completed")
        } finally {
            finishPlaybackRelease()
        }
    }

    private fun logPlaybackReleaseBegin() {
        NPLogger.d(
            "NERI-PlayerManager",
            "release(): begin, currentSong=${nowPlaying.currentSong.value?.name}, queueSize=${queueStore.snapshot().playlist.size}, currentIndex=${queueStore.snapshot().currentIndex}, isPlaying=${playbackStatus.isPlaying.value}, mediaUrl=${playbackLogReference(currentMedia.mediaUrl.value)}, stack=[${debugStackHint()}]"
        )
    }

    private fun preparePlaybackRelease() {
        playbackResume.updateResumeRequested(false)
        runtimeSession.playbackTransportOwner.resetForRelease()
        playbackStartupWatchdog.cancel(reason = "release")
        playbackRuntimeWatchdog.reset(reason = "release")
        PlaybackNetworkResumeOwner.disarm("release")
        playbackCandidates.clear()
        StartupAudioFocusController.release("player_release")

        runtimeSession.audioDeviceRouteOwner.release()
    }

    private fun stopPlaybackForRelease() {
        progressUpdates.stopProgressUpdatesImpl()
        playbackVolume.cancelVolumeFade(resetToFull = true)
        playbackVolume.clearAudioRouteMuteSuppression(
            reason = "release",
            preserveExplicitRestore = false
        )
        playbackVolume.cancelPendingPauseRequest(resetVolumeToFull = true)
        runtimeSession.audioDeviceRouteOwner.cancelBluetoothDisconnectPause()
        runtimeSession.playbackStatsOwner.flushAsync("release", stopTracking = true, writesEnabled = engine.initialized)
    }

    private fun releaseUsbSessionsAndJobs() {
        runtimeSession.playbackSoundOwner.cancelPersistenceForRelease()
        runtimeSession.usbPlaybackRouteOwner.release()
        DlnaCastManager.release()
    }

    private fun releaseMediaJobsAndLyrics(): Unit = externalLyricOutput.withReleaseMonitor {
        playbackAttempt.cancelPlayJob()
        genericUrlPrefetch.release()
        externalLyricOutput.discardLyricsForRelease()
        playerPreferences.resetLyricOutputsForRelease()
        externalLyricOutput.clearLine()
        externalLyricOutput.releaseLiveSurfaces()
        FloatingLyricsOverlayManager.release()
        LyriconManager.release()
    }

    private fun releasePlayerEngine() {
        engine.stopAndReleasePlayer()
        runtimeSession.playbackSoundOwner.releaseEngine()
        runtimeSession.stopAudioOutputRouteMonitor()
        nowPlaying.publishPlayWhenReady(false)
        nowPlaying.publishPlayerPlaybackState(Player.STATE_IDLE)
        engine.releaseMediaCache()
        engine.closeConditionalHttpFactory()
        engine.detachConditionalHttpFactory()
    }

    private fun clearPlaybackStateAfterRelease() {
        playbackStatus.publishPlaying(PlaybackStatusWriter.LIFECYCLE, false)
        currentMedia.clear()
        port.clearCurrentSong()
        queueStore.publish(emptyList(), -1)
        playbackProgressOwner.clearPendingSeekPosition()
        playbackStatus.publishPosition(PlaybackStatusWriter.LIFECYCLE, 0L)

        playbackAttempt.resetPlayFailures()
    }

    private fun finishPlaybackRelease() {
        runtimeSession.stopSystemMixedPlaybackGuard()
        runtimeSession.mixedPlaybackFocus.release()
        runtimeSession.stopStorageMonitor()
        engine.markUninitialized()
        localPlaylists.markNotReady()
        AudioReactive.setEnabledChangeListener(null)
        LiveSound.tap.setDemandListener(null)
        engine.resetPcmAudioProcessingRequirement()
        runCatching { engine.closeConditionalHttpFactory() }
            .onFailure { NPLogger.w("NERI-PlayerManager", "release(): final conditional factory close failed", it) }
        engine.detachConditionalHttpFactory()
        UsbExclusiveSessionController.forceStopAllSessions("player_release_finally")
        UsbExclusiveSystemSoundGuard.forceRelease(engine.application, "player_release_finally")
        StartupAudioFocusController.forceRelease("player_release_finally")
    }
}

internal interface PlayerReleasePort {
    fun clearCurrentSong()
}
