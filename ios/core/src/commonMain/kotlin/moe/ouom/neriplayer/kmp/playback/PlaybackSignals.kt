package moe.ouom.neriplayer.kmp.playback

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import moe.ouom.neriplayer.kmp.model.Song

/** 这台设备开始放一批歌。[songs] 是打乱之前的顺序，[index] 是点的那首 */
internal class QueueStart(val songs: List<Song>, val index: Int, val isFromMod: Boolean)

/** 一首歌听完或者被切走。[heardMs] 是真正听的时间，不含拖动和暂停。快放完时手动切走也算 [completed]，只有自己放到头的才算 [ended] */
internal class FinishedPlay(val song: Song, val heardMs: Long, val completed: Boolean, val ended: Boolean)

/** 放一首歌之前先问它。没有人要问时 [asks] 是 false，什么都不多做 */
internal interface PlaybackGate {
    val asks: Boolean
    suspend fun mayPlay(song: Song): Boolean

    /** 队列里每一首都不让放，已经停下来了 */
    fun onAllRefused()
}

/** 没有人听的时候什么也不留，听的人来不及时丢掉旧的，播放不会等 */
internal fun <T> signal(): MutableSharedFlow<T> = MutableSharedFlow(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
