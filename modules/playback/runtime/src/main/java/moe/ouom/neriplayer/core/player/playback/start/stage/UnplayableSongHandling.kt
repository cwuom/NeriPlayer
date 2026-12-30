package moe.ouom.neriplayer.core.player.playback.start.stage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.ltw.listenTogetherStableKeyOrNull
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.PlaybackFailureRecoveryOwner
import moe.ouom.neriplayer.core.player.playback.PlaybackResolutionFailure
import moe.ouom.neriplayer.core.player.playback.ServerPlaybackRecovery
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.start.ModPlaybackGate
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartTransportPort
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.PlayerEventChannels
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

/** 这首歌放不成时怎么收尾：跳过、停下、等房间给地址，或者提示出错 */
internal class UnplayableSongHandling(
    private val queueStore: PlayerQueueStateStore,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val statePersistence: PlayerStatePersistence,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val serverRecovery: ServerPlaybackRecovery,
    private val eventChannels: PlayerEventChannels,
    private val failureRecovery: PlaybackFailureRecoveryOwner,
    private val modGate: ModPlaybackGate,
    private val transportPort: SongPlaybackStartTransportPort,
) {
    suspend fun skipRefused(request: PlaybackStartRequest, limit: PlaybackLimit? = null) = withContext(Dispatchers.Main) {
        if (request.requestToken != playbackAttempt.requestToken) return@withContext
        val queue = queueStore.snapshot()
        modGate.skip(request.song, queue.playlist, request.requestToken) { wholeQueue ->
            // 能放的都被拒绝了，停在这里，后面剩下的只有名单里的歌
            if (wholeQueue) PlaybackDislikes.installed?.onFinished(queue)
            failureRecovery.onRefused(
                request.requestToken, request.commandSource, wholeQueue,
                limit?.takeIf { it.kind == PlaybackLimit.Kind.Refused }
            )
            playbackAttempt.requestToken
        }
    }

    /** 模组要求停在这里，来源说的原因仍要告诉用户 */
    suspend fun stopAt(request: PlaybackStartRequest, media: SongUrlResult.Success) {
        withContext(Dispatchers.Main) {
            if (request.requestToken == playbackAttempt.requestToken) {
                transportPort.stopPlaybackPreservingQueue(clearMediaUrl = true)
            }
        }
        media.noticeMessage?.let { eventChannels.emitPlayerEvent(PlayerEvent.ShowNotice(it, media.noticeAction)) }
    }

    suspend fun handle(request: PlaybackStartRequest, outcome: PlaybackSourceOutcome.Unplayable) {
        when (outcome.result) {
            is SongUrlResult.Success -> Unit
            SongUrlResult.WaitingForAuthoritativeStream -> {
                NPLogger.d(
                    "NERI-PlayerManager",
                    "Waiting for authoritative listen-together stream: song=${request.song.name}, " +
                        "stableKey=${request.song.listenTogetherStableKeyOrNull()}"
                )
                waitForSharedStream(request)
            }
            is SongUrlResult.RequiresLogin -> reportUnlessShared(request, outcome, PlaybackResolutionFailure.LOGIN_REQUIRED)
            is SongUrlResult.Failure -> {
                if (serverRecovery.preserveServerPlaybackForRetry(request.song, request.resumePositionMs, request.requestToken)) return
                reportUnlessShared(request, outcome, PlaybackResolutionFailure.URL_UNAVAILABLE)
            }
        }
    }

    private suspend fun reportUnlessShared(
        request: PlaybackStartRequest,
        outcome: PlaybackSourceOutcome.Unplayable,
        failure: PlaybackResolutionFailure,
    ) {
        if (listenTogetherGate.shouldAwaitSharedStreamFallback(request.song, localResolutionRequiresSharedStream = true)) {
            waitForSharedStream(request)
            return
        }
        withContext(Dispatchers.Main) {
            failureRecovery.onResolutionFailure(
                requestToken = request.requestToken,
                failure = failure,
                commandSource = request.commandSource,
                limit = outcome.limit,
                stops = outcome.stops
            )
        }
    }

    private suspend fun waitForSharedStream(request: PlaybackStartRequest) {
        withContext(Dispatchers.Main) {
            transportPort.stopCurrentPlaybackForListenTogetherAwaitingStream()
        }
        statePersistence.scheduleStatePersist(positionMs = request.resumePositionMs, shouldResumePlayback = true)
    }
}
