@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback.start.stage

import android.os.SystemClock
import androidx.media3.common.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.PlaybackFadePreferencesOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.playback.start.PlaybackLifecyclePort
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartTransportPort
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.policy.command.USB_TRACK_TRANSITION_PROTECTION_FADE_DURATION_MS
import moe.ouom.neriplayer.core.player.policy.pending.shouldApplyResolvedMedia
import moe.ouom.neriplayer.core.player.policy.pending.shouldApplyResolvedMediaSideEffects
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlayerEventChannels
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors
import moe.ouom.neriplayer.core.player.url.allowsCustomCacheKey
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.playbackAudioDescription
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.resolvePlaybackAudioInfoForListenTogetherStreamCandidate
import moe.ouom.neriplayer.data.ltw.playback.shouldShowListenTogetherPreviewClipNotice
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

/** 地址找到以后：旧的淡出，选一个候选地址，公布结果，再交给播放器 */
internal class ResolvedMediaStart(
    private val playbackFade: PlaybackFadePreferencesOwner,
    private val playbackVolume: PlaybackVolumeOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val statePersistence: PlayerStatePersistence,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val transportPort: SongPlaybackStartTransportPort,
    private val prefetch: PlaybackStartPrefetch,
    private val selection: ResolvedMediaSelection,
    private val publication: ResolvedMediaPublication,
    private val loader: PlayerMediaLoader,
) {
    private enum class Step { LOADED, WAITING_FOR_ROOM, OUTDATED }

    suspend fun start(
        request: PlaybackStartRequest,
        media: SongUrlResult.Success,
        scope: CoroutineScope,
        onPlaybackStarted: () -> Unit,
    ) {
        if (isOutdated(request, scope, "媒体项装载前")) return
        playbackVolume.fadeOutCurrentPlaybackIfNeeded(
            enabled = request.useTrackTransitionFade || request.useUsbTransitionProtection,
            fadeOutDurationMs = if (request.useUsbTransitionProtection) {
                USB_TRACK_TRANSITION_PROTECTION_FADE_DURATION_MS
            } else {
                playbackFade.current.crossfadeOutDurationMs
            }
        )
        if (isOutdated(request, scope, "淡出期间")) return
        when (withContext(Dispatchers.Main) { load(request, media, this, onPlaybackStarted) }) {
            Step.LOADED -> prefetch.warmNextYouTubeMusic()
            Step.WAITING_FOR_ROOM ->
                statePersistence.scheduleStatePersist(positionMs = request.resumePositionMs, shouldResumePlayback = true)
            Step.OUTDATED -> logOutdated(request, "装载前")
        }
    }

    private suspend fun load(
        request: PlaybackStartRequest,
        media: SongUrlResult.Success,
        scope: CoroutineScope,
        onPlaybackStarted: () -> Unit,
    ): Step {
        val song = request.song
        if (!mayApply(request, active = true)) return Step.OUTDATED
        if (listenTogetherGate.shouldAwaitSharedStreamFallback(song, localResolutionRequiresSharedStream = media.isPreviewClip)) {
            transportPort.stopCurrentPlaybackForListenTogetherAwaitingStream()
            return Step.WAITING_FOR_ROOM
        }
        publication.publishNotice(song, media)
        val cacheKey = selection.cacheKey(song, media)
        prefetch.onResolved(song, cacheKey)
        val chosen = selection.select(request, media, cacheKey) { mayApply(request, active = true) }
        // 等缓存核对完的工夫可能又换了歌
        if (!mayApply(request, scope.isActive)) return Step.OUTDATED
        val mediaItem = selection.mediaItem(song, chosen, cacheKey)
        publication.publishMedia(request, chosen, media.expiresAtMs)
        loader.load(request, mediaItem, chosen.url, onPlaybackStarted)
        return Step.LOADED
    }

    private fun mayApply(request: PlaybackStartRequest, active: Boolean): Boolean = shouldApplyResolvedMediaSideEffects(
        requestGeneration = request.requestToken,
        currentRequestGeneration = playbackAttempt.requestToken,
        requestActive = active
    )

    private fun isOutdated(request: PlaybackStartRequest, scope: CoroutineScope, stage: String): Boolean {
        if (shouldApplyResolvedMedia(request.requestToken, playbackAttempt.requestToken) && scope.isActive) return false
        logOutdated(request, stage)
        return true
    }

    private fun logOutdated(request: PlaybackStartRequest, stage: String) = NPLogger.d(
        "NERI-PlayerManager",
        "播放请求在${stage}过期: id=${request.song.id}, requestToken=${request.requestToken}, currentToken=${playbackAttempt.requestToken}"
    )
}

/** 选中的那个地址，以及它在缓存里能不能用自己的键 */
internal class ResolvedPlaybackCandidate(
    val url: String,
    val mimeType: String?,
    val audioInfo: PlaybackAudioInfo?,
    val allowsCustomCacheKey: Boolean,
)

/** 候选地址自己说明的为准，没说的沿用解析结果 */
private class ChosenAddress(private val candidate: PlaybackUrlCandidate?, private val media: SongUrlResult.Success) {
    val url: String get() = candidate?.url ?: media.url
    val mimeType: String? get() = candidate?.mimeType ?: media.mimeType
    val expectedContentLength: Long? get() = candidate?.expectedContentLength ?: media.expectedContentLength
    val representationIdentity: String? get() = candidate?.representationIdentity ?: media.representationIdentity
}

internal class ResolvedMediaSelection(
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val playbackCandidates: PlaybackCandidateFailover,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val playbackCacheDescriptors: PlaybackCacheDescriptors,
    private val playbackMediaItems: PlaybackMediaItems,
) {
    fun cacheKey(song: SongItem, media: SongUrlResult.Success): String =
        media.cacheKeyOverride ?: playbackMediaItems.computeCacheKey(song)

    suspend fun select(
        request: PlaybackStartRequest,
        media: SongUrlResult.Success,
        cacheKey: String,
        mayApply: () -> Boolean,
    ): ResolvedPlaybackCandidate {
        playbackCandidates.configure(media, request.resumePositionMs, request.commandSource)
        val candidate = playbackAttempt.currentCandidate()
        val address = ChosenAddress(candidate, media)
        val audioInfo = resolvePlaybackAudioInfoForListenTogetherStreamCandidate(
            candidate = candidate,
            resolvedAudioInfo = media.audioInfo,
            existingAudioInfo = currentMedia.audioInfo.value
        )
        val cacheSynchronization = playbackCacheDescriptors.synchronizeCachedPlaybackDescriptor(
            cacheKey = cacheKey,
            ownerSong = request.song,
            audioInfo = audioInfo,
            expectedContentLength = address.expectedContentLength,
            representationIdentity = address.representationIdentity,
            shouldApplyMutation = mayApply
        )
        NPLogger.i(
            "NERI-PlayerManager",
            "playback media resolved: token=${request.requestToken}, id=${request.song.id}, song=${request.song.name}, " +
                "audio=${playbackAudioDescription(audioInfo)}, mime=${address.mimeType}, preview=${media.isPreviewClip}, " +
                "candidates=${playbackAttempt.candidates.size}, contentLength=${address.expectedContentLength}, " +
                "cacheKey=$cacheKey, cacheSync=$cacheSynchronization, url=${playbackLogReference(address.url)}, " +
                "elapsedMs=${SystemClock.elapsedRealtime() - request.startedAtMs}"
        )
        return ResolvedPlaybackCandidate(address.url, address.mimeType, audioInfo, cacheSynchronization.allowsCustomCacheKey())
    }

    fun mediaItem(song: SongItem, chosen: ResolvedPlaybackCandidate, cacheKey: String): MediaItem =
        playbackMediaItems.buildMediaItem(
            nowPlaying.currentSong.value ?: song,
            chosen.url,
            cacheKey,
            chosen.mimeType,
            allowCustomCacheKey = chosen.allowsCustomCacheKey
        )
}

/** 把找到的地址、音质和时长告诉界面、歌词和存档 */
internal class ResolvedMediaPublication(
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val statePersistence: PlayerStatePersistence,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val externalLyricOutput: ExternalLyricOutputOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val eventChannels: PlayerEventChannels,
    private val lifecycle: PlaybackLifecyclePort,
) {
    fun publishNotice(song: SongItem, media: SongUrlResult.Success) {
        media.noticeMessage?.let { message ->
            if (shouldShowListenTogetherPreviewClipNotice(
                    isPreviewClip = media.isPreviewClip,
                    listenerAudioLinkSharingActive = listenTogetherGate.isAudioLinkFallbackEnabled(),
                    controllerLinkConfirmedUnavailable = listenTogetherGate.isAuthoritativeStreamConfirmedUnavailable(song)
                )
            ) {
                val event = PlayerEvent.ShowNotice(message, media.noticeAction)
                runtimeSession.ioScope.launch { eventChannels.emitPlayerEvent(event) }
            }
        }
        playbackProgressOwner.maybeUpdateSongDuration(song, media.durationMs ?: 0L)
    }

    fun publishMedia(request: PlaybackStartRequest, chosen: ResolvedPlaybackCandidate, expiresAtMs: Long?) {
        externalLyricOutput.syncLyriconSong(nowPlaying.currentSong.value ?: request.song)
        currentMedia.publishMediaUrl(chosen.url)
        currentMedia.publishAudioInfo(chosen.audioInfo)
        lifecycle.updateAudioOffloadPreferences("resolved_stream_source")
        currentMedia.markResolvedAt(SystemClock.elapsedRealtime(), expiresAtMs)
        statePersistence.scheduleStatePersist(
            positionMs = request.resumePositionMs,
            shouldResumePlayback = !request.startPaused
        )
    }
}
