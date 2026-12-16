package moe.ouom.neriplayer.core.player.playback

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.policy.command.ManualResumePlaybackDecision
import moe.ouom.neriplayer.core.player.policy.command.resolveManualResumePlaybackDecision
import moe.ouom.neriplayer.core.player.policy.pending.shouldApplyResolvedMedia
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.isServerSong

internal class ServerPlaybackRecovery(
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val playerPreferences: PlayerPreferencesOwner,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val urlRefresh: PlaybackUrlRefreshState,
    private val persistence: PlayerStatePersistence,
    private val port: ServerPlaybackRecoveryPort
) {
    /** Preserve the failed server song's retry position without changing ordinary resume settings. */
    internal fun resolveManualResumeWithServerRecovery(
        song: SongItem?, isPlayerPrepared: Boolean
    ): ManualResumePlaybackDecision {
        val serverRetryPosition = song?.let { current ->
            urlRefresh.serverRecoveryPositionFor(AppQueueSongIdentity.stableKey(current))
        }
        return resolveManualResumePlaybackDecision(
            keepLastPlaybackProgressEnabled =
                playerPreferences.behavior.keepLastPlaybackProgressEnabled || serverRetryPosition != null,
            restoredResumePositionMs = serverRetryPosition ?: playbackResume.restoredResumePositionMs,
            persistedPlaybackPositionMs = serverRetryPosition ?: playbackStatus.positionMs.value,
            isPlayerPrepared = isPlayerPrepared,
            currentMediaUrlResolvedAtMs = currentMedia.resolvedAtMs
        )
    }

    /** Preserve the latest seek, including zero, when a server URL request fails in this session. */
    internal suspend fun preserveServerPlaybackForRetry(
        song: SongItem, positionMs: Long, requestToken: Long
    ): Boolean {
        if (!song.isServerSong()) return false
        withContext(Dispatchers.Main) {
            if (!shouldApplyResolvedMedia(requestToken, playbackAttempt.requestToken)) return@withContext
            val retryPositionMs = playbackProgressOwner.pendingSeekPositionOrNull() ?: positionMs
            NPLogger.w("NERI-ServerPlayback", "keep server track for manual retry: id=${song.id}, token=$requestToken, positionMs=$retryPositionMs")
            port.stopPlaybackPreservingQueue(clearMediaUrl = true)
            playbackStatus.publishPosition(PlaybackStatusWriter.RECOVERY, retryPositionMs)
            playbackResume.setRestored(retryPositionMs, shouldResume = false)
            urlRefresh.rememberServerRecoveryPosition(AppQueueSongIdentity.stableKey(song), retryPositionMs)
            persistence.scheduleStatePersist(positionMs = retryPositionMs, shouldResumePlayback = false)
        }
        return true
    }
}

internal interface ServerPlaybackRecoveryPort {
    fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean)
}
