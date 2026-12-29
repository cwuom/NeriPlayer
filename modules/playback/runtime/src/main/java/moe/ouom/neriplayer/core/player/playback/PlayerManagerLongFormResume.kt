package moe.ouom.neriplayer.core.player.playback

import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner

/** 补跳转只在播放刚开始时生效，用户此后自己拖动的进度不会被覆盖 */
internal const val LATE_LONG_FORM_RESUME_MAX_ELAPSED_MS = 3_000L

internal fun shouldApplyLateLongFormResume(
    sameRequest: Boolean,
    sameSong: Boolean,
    currentPositionMs: Long,
    rememberedPositionMs: Long
): Boolean = sameRequest && sameSong &&
    currentPositionMs <= LATE_LONG_FORM_RESUME_MAX_ELAPSED_MS &&
    rememberedPositionMs > currentPositionMs

internal class LateLongFormResume(
    private val historyRepo: () -> PlayHistoryRepository,
    private val session: PlayerRuntimeSession,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val status: PlaybackStatusOwner,
    private val nowPlaying: NowPlayingStateOwner,
    private val port: LateLongFormResumePort
) {
    /**
     * 冷启动后播放历史在后台加载，立即开始的长音频查不到上次位置只能从头播放；
     * 历史加载完成后，若仍是同一次播放且几乎没有前进，再按记录的位置补一次跳转
     */
    fun resumeLongFormWhenHistoryLoads(
        song: SongItem,
        allowRememberedPosition: Boolean,
        requestToken: Long
    ) {
        val history = historyRepo()
        if (!allowRememberedPosition || history.isHistoryLoaded) return
        val positionGeneration = playbackAttempt.positionGeneration
        session.mainScope.launch {
            if (!history.awaitHistoryLoaded()) return@launch
            if (playbackAttempt.positionGeneration != positionGeneration) return@launch
            val currentPositionMs = status.positionMs.value
            val rememberedPositionMs = port.resolveRememberedLongFormPlaybackStartPosition(
                song = song,
                requestedPositionMs = 0L,
                allowRememberedPosition = true
            )
            if (
                shouldApplyLateLongFormResume(
                    sameRequest = playbackAttempt.requestToken == requestToken,
                    sameSong = nowPlaying.currentSong.value?.sameIdentityAs(song) == true,
                    currentPositionMs = currentPositionMs,
                    rememberedPositionMs = rememberedPositionMs
                )
            ) {
                port.resumeAt(song, rememberedPositionMs)
            }
        }
    }
}

internal interface LateLongFormResumePort {
    fun resolveRememberedLongFormPlaybackStartPosition(song: SongItem, requestedPositionMs: Long, allowRememberedPosition: Boolean): Long
    fun resumeAt(song: SongItem, positionMs: Long)
}
