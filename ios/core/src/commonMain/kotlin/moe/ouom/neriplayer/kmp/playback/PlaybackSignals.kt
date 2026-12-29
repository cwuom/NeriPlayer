package moe.ouom.neriplayer.kmp.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind

/** 这台设备开始放一批歌。[songs] 是打乱之前的顺序，[index] 是点的那首 */
internal class QueueStart(val songs: List<Song>, val index: Int, val isFromMod: Boolean)

/** 一首歌听完或者被切走。[heardMs] 是真正听的时间，不含拖动和暂停。快放完时手动切走也算 [completed]，只有自己放到头的才算 [ended] */
internal class FinishedPlay(val song: Song, val heardMs: Long, val completed: Boolean, val ended: Boolean)

/** 一首歌放不了，应用自己的办法都试过了。[hadStream] 是拿到了播放地址，放的时候才出错 */
internal class FailedPlay(val song: Song, val kind: ErrorKind, val hadStream: Boolean)

/** 这台设备上拖到了哪里，跟着房间走的不算 */
internal class UserSeek(val song: Song, val positionMs: Long)

/** 放不了时接下来怎么办 */
internal enum class FailureAnswer { RETRY, SKIP, STOP }

/** 只有试听，或者来源不让放时，模组说怎么办 */
internal enum class LimitAnswer { PLAY, SKIP, STOP }

/** 模组说停在这一首。[cause] 是为什么放不了，只有试听时为空 */
internal class StoppedByGateException(cause: Throwable?) : Exception("stopped by the gate", cause)

/** 放一首歌之前先问它。没有人要问时 [asks]、[choosesQuality] 都是 false，什么都不多做 */
internal interface PlaybackGate {
    val asks: Boolean
    suspend fun mayPlay(song: Song): Boolean

    /** 有没有模组要按歌选音质 */
    val choosesQuality: Boolean get() = false

    /** 这一首用什么音质放，不改时原样返回 */
    suspend fun chosen(song: Song, options: PlaybackOptions): PlaybackOptions = options

    /**
     * 这首放不了。有模组过问时返回 true，它答好以后调用 [decide]，[scope] 取消了就不再调用。
     * [failuresInRow] 是连着失败了几次，中间放出来过就从头数起
     */
    fun onFailure(scope: CoroutineScope, failure: FailedPlay, failuresInRow: Int, decide: (FailureAnswer) -> Unit): Boolean = false

    /** 有没有模组要管只有试听和放不了的歌 */
    val asksWhenLimited: Boolean get() = false

    /** [song] 只给了试听（[stream] 不为空），或者没有拿到地址。没有模组过问时返回 null */
    suspend fun limited(song: Song, stream: ResolvedStream?): LimitAnswer? = null

    /** 队列里每一首都不让放，已经停下来了 */
    fun onAllRefused()
}

/** 没有人听的时候什么也不留，听的人来不及时丢掉旧的，播放不会等 */
internal fun <T> signal(): MutableSharedFlow<T> = MutableSharedFlow(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
