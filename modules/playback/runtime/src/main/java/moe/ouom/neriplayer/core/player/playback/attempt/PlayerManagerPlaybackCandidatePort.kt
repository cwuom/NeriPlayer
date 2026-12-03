@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback.attempt

import android.os.SystemClock
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lifecycle.updateAudioOffloadPreferences
import moe.ouom.neriplayer.core.player.persistence.scheduleStatePersist
import moe.ouom.neriplayer.core.player.playback.preparePlayerForManagedStart
import moe.ouom.neriplayer.core.player.playback.startPlayerPlaybackWithFade
import moe.ouom.neriplayer.core.player.playback.startProgressUpdates
import moe.ouom.neriplayer.core.player.policy.command.resolvePlaybackStartPlan
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.url.allowsCustomCacheKey
import moe.ouom.neriplayer.core.player.url.currentPlaybackCacheKeyForRecovery
import moe.ouom.neriplayer.core.player.url.invalidateCachedResourceForPlaybackRecovery
import moe.ouom.neriplayer.core.player.url.refreshCurrentSongUrlImpl
import moe.ouom.neriplayer.core.player.url.resolvePlaybackAudioInfoForListenTogetherStreamCandidate
import moe.ouom.neriplayer.core.player.url.synchronizeCachedPlaybackDescriptor
import moe.ouom.neriplayer.core.player.watchdog.shouldInvalidateStalePlaybackCache
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate

internal object PlayerManagerPlaybackCandidatePort : PlaybackCandidateFailoverPort {
    override fun mainScope(): CoroutineScope = PlayerManager.mainScope

    override fun player(): Player = PlayerManager.player

    override fun displayedPositionMs(): Long = PlayerManager.playbackPositionFlow.value

    override fun resumePlaybackRequested(): Boolean = PlayerManager.resumePlaybackRequested

    override fun isListenTogetherActive(): Boolean = PlayerManager.isListenTogetherActive()

    override fun isUrlRefreshInFlight(): Boolean = PlayerManager.urlRefresh.hasInFlightRefresh()

    override fun pendingSeekPositionOrNull(): Long? = PlayerManager.pendingSeekPositionOrNull()

    override fun currentPlaybackCacheKeyForRecovery(): String? = PlayerManager.currentPlaybackCacheKeyForRecovery()

    override fun refreshForDeferredBiliAlternates(
        resumePositionMs: Long,
        reason: String,
        commandSource: PlaybackCommandSource,
        cacheKeyToInvalidateBeforeResolve: String?,
        failedNeteaseAutoBiliCandidateId: String
    ) {
        PlayerManager.refreshCurrentSongUrlImpl(
            resumePositionMs = resumePositionMs,
            allowFallback = false,
            reason = reason,
            bypassCooldown = true,
            resumedPlaybackCommandSource = commandSource,
            cacheKeyToInvalidateBeforeResolve = cacheKeyToInvalidateBeforeResolve,
            failedNeteaseAutoBiliCandidateId = failedNeteaseAutoBiliCandidateId
        )
    }

    override suspend fun applyCandidate(
        candidate: PlaybackUrlCandidate,
        resumePositionMs: Long,
        requestToken: Long,
        staleCacheKey: String?,
        invalidateCurrentCache: Boolean,
        recoveryReason: String
    ) {
        with(PlayerManager) {
            val song = currentSongFlow.value ?: return
            if (requestToken != playbackRequestToken) return
            val cacheKey = candidate.cacheKeyOverride ?: computeCacheKey(song)
            if (
                shouldInvalidateStalePlaybackCache(
                    invalidateCurrentCache = invalidateCurrentCache,
                    staleCacheKey = staleCacheKey,
                    nextCacheKey = cacheKey
                )
            ) {
                invalidateCachedResourceForPlaybackRecovery(
                    cacheKey = staleCacheKey.orEmpty(),
                    reason = recoveryReason,
                    shouldApplyMutation = { requestToken == playbackRequestToken }
                )
            }
            if (requestToken != playbackRequestToken) return
            val selectedAudioInfo = resolvePlaybackAudioInfoForListenTogetherStreamCandidate(
                candidate = candidate,
                resolvedAudioInfo = null,
                existingAudioInfo = currentMedia.audioInfo.value
            )
            val cacheSynchronization = synchronizeCachedPlaybackDescriptor(
                cacheKey = cacheKey,
                ownerSong = song,
                audioInfo = selectedAudioInfo,
                expectedContentLength = candidate.expectedContentLength,
                representationIdentity = candidate.representationIdentity,
                shouldApplyMutation = { requestToken == playbackRequestToken }
            )
            if (requestToken != playbackRequestToken) return
            currentMedia.publishAudioInfo(selectedAudioInfo)
            updateAudioOffloadPreferences("playback_candidate_source")
            val mediaItem = buildMediaItem(
                song = song,
                url = candidate.url,
                cacheKey = cacheKey,
                mimeType = candidate.mimeType,
                allowCustomCacheKey = cacheSynchronization.allowsCustomCacheKey()
            )
            preparePlayerForManagedStart(resolvePlaybackStartPlan(shouldFadeIn = false, fadeDurationMs = 0L))
            playbackAttempt.resetTrackEndDeduplication()
            applyWakeModeForPlaybackUrl(candidate.url)
            player.setMediaItem(mediaItem)
            playbackAttempt.markMediaLoaded(requestToken)
            syncExoRepeatMode()
            if (resumePositionMs > 0L) {
                player.seekTo(resumePositionMs)
                playbackStatus.publishPosition(PlaybackStatusWriter.RECOVERY, resumePositionMs)
            }
            if (!recoveryReason.startsWith("runtime_stall")) {
                playbackRuntimeWatchdog.reset(reason = "candidate_applied")
            }
            playbackAttempt.resetProgressBaseline(resumePositionMs)
            clearPendingSeekPosition()
            currentMedia.publishResolvedMediaUrl(candidate.url, SystemClock.elapsedRealtime())
            player.prepare()
            startPlayerPlaybackWithFade(resolvePlaybackStartPlan(shouldFadeIn = false, fadeDurationMs = 0L))
            startProgressUpdates()
            scheduleStatePersist(positionMs = resumePositionMs, shouldResumePlayback = true)
            playbackStartupWatchdog.schedule(reason = "candidate_switch")
        }
    }
}
