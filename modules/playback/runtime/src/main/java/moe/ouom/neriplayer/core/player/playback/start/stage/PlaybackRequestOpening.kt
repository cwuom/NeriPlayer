package moe.ouom.neriplayer.core.player.playback.start.stage

import moe.ouom.neriplayer.core.player.audio.wake.PlaybackTransitionWakeLock
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.playback.BiliSponsorBlockPlaybackController
import moe.ouom.neriplayer.core.player.playback.BiliVideoSkipPlaybackController
import moe.ouom.neriplayer.core.player.playback.LateLongFormResume
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.data.model.SongItem

/** 停掉上一次起播，换上新的请求编号。从这里起，还没做完的旧请求都不能再动播放器 */
internal class PlaybackRequestOpening(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val lateLongFormResume: LateLongFormResume,
    private val prefetch: PlaybackStartPrefetch,
) {
    /** 下一次请求会拿到的编号，只用来写日志 */
    val nextToken: Long get() = playbackAttempt.requestToken + 1

    fun open(song: SongItem, allowRememberedPosition: Boolean): Long {
        playbackAttempt.cancelPlayJobKeepingHandle()
        prefetch.cancelUnrelated(song)
        playbackAttempt.advanceRequestToken()
        val requestToken = playbackAttempt.requestToken
        lateLongFormResume.resumeLongFormWhenHistoryLoads(song, allowRememberedPosition, requestToken)
        BiliSponsorBlockPlaybackController.onPlaybackRequestStarted(song, requestToken)
        BiliVideoSkipPlaybackController.onPlaybackRequestStarted(song, requestToken)
        if (PlaybackMediaItemFactory.isBiliSource(song) && !listenTogetherGate.isActive()) {
            BiliVideoSkipPlaybackController.prepareActiveBiliTrackTarget(
                song = song,
                requestToken = requestToken,
                scope = runtimeSession.ioScope
            )
        }
        PlaybackTransitionWakeLock.acquire(
            context = engine.application,
            requestToken = requestToken,
            reason = "play_at_index"
        )
        return requestToken
    }
}
