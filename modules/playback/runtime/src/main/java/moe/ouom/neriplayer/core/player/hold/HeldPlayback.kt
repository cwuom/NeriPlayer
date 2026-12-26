@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.hold

import android.os.SystemClock
import androidx.media3.common.Player
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.currentPositionMsOr
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.policy.network.PlaybackNetworkResumeRequest
import moe.ouom.neriplayer.core.player.policy.network.shouldResumePlaybackAfterNetworkRestored
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent

private const val TAG = "NERI-HeldPlayback"

/**
 * 歌曲的来源暂时没了（断网，或者存储卡、U 盘被拔掉）时停在原位，来源回来以后从同一个位置接着放。
 * 等什么、等到了没有由调用方决定，这里只管停和续
 */
internal class HeldPlayback(
    private val engine: PlayerEngineHandles,
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val port: HeldPlaybackPort
) {
    val playbackRequested: Boolean get() = playbackResume.resumeRequested

    /** 播放器里装着歌，或者正在装；这时它可能还占着歌曲文件 */
    val sourceOpen: Boolean
        get() = playbackAttempt.isPendingMediaLoadActive() ||
            engine.isPlayerInitialized() && engine.player.playbackState != Player.STATE_IDLE

    /**
     * 强制停止后播放器不再保留进度，恢复时显式从这里继续，不依赖“保留上次进度”设置。
     * 切歌解析途中播放器里还是上一首，要用这次加载请求的位置
     */
    private fun positionMs(): Long = if (playbackAttempt.isPendingMediaLoadActive()) {
        playbackAttempt.pendingMediaLoadPositionMs
    } else {
        engine.player.currentPositionMsOr(playbackStatus.positionMs.value)
    }.coerceAtLeast(0L)

    /** 停下并交还输出和打开的文件，返回恢复播放要用的凭据 */
    fun stop(song: SongItem, reason: String): PlaybackNetworkResumeRequest {
        val positionMs = positionMs()
        port.pauseImpl(
            forcePersist = true,
            commandSource = PlaybackCommandSource.LOCAL_SAFETY,
            allowFadeOut = false,
            debugReason = reason,
            flushPlayerOutput = true
        )
        return PlaybackNetworkResumeRequest(
            songKey = song.stableKey(),
            requestToken = playbackAttempt.requestToken,
            positionGeneration = playbackAttempt.positionGeneration,
            positionMs = positionMs,
            armedAtElapsedMs = SystemClock.elapsedRealtime(),
            reason = reason
        )
    }

    /**
     * 局域网一起听接管声音以后，本机播放器只是停在后面。这时按暂停处理会停掉整个房间，
     * 所以只松开它占着的文件，返回停下的位置；没有房间时什么也不做，返回 null
     */
    fun releaseBehindRoom(): Long? {
        if (!port.isRoomAudioActive()) return null
        val positionMs = positionMs()
        engine.player.stop()
        return positionMs
    }

    fun canResume(request: PlaybackNetworkResumeRequest): Boolean = shouldResumePlaybackAfterNetworkRestored(
        request = request,
        nowElapsedMs = SystemClock.elapsedRealtime(),
        currentSongKey = nowPlaying.currentSong.value?.stableKey(),
        currentRequestToken = playbackAttempt.requestToken,
        currentPositionGeneration = playbackAttempt.positionGeneration,
        playbackRequested = playbackResume.resumeRequested
    )

    fun resume(request: PlaybackNetworkResumeRequest) {
        // 停下时没有向一起听房间发命令；听众受房间规则限制时用安全来源恢复，同样不广播
        val commandSource = if (port.isLocalRoomControlRestricted()) {
            PlaybackCommandSource.LOCAL_SAFETY
        } else {
            PlaybackCommandSource.LOCAL
        }
        NPLogger.i(TAG, "source is back, resuming held playback: reason=${request.reason}, source=$commandSource")
        port.playImpl(commandSource = commandSource, resumePositionOverrideMs = request.positionMs)
    }

    fun notice(resId: Int) = port.postPlayerEvent(PlayerEvent.ShowNotice(port.getLocalizedString(resId)))
}

internal interface HeldPlaybackPort {
    fun pauseImpl(forcePersist: Boolean, commandSource: PlaybackCommandSource, allowFadeOut: Boolean, debugReason: String, flushPlayerOutput: Boolean)
    fun playImpl(commandSource: PlaybackCommandSource, resumePositionOverrideMs: Long?)
    fun postPlayerEvent(event: PlayerEvent)
    fun getLocalizedString(resId: Int): String
    fun isLocalRoomControlRestricted(): Boolean
    fun isRoomAudioActive(): Boolean
}
