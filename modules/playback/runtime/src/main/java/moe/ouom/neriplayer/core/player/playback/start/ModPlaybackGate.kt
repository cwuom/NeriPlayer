package moe.ouom.neriplayer.core.player.playback.start

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate

/** 播放前问模组放不放。边问边找播放地址，允许播放时听歌的人不用多等 */
internal class ModPlaybackGate(
    /** 找播放地址之前先问好用什么音质，null 表示不问 */
    val chooseQuality: (suspend (song: SongItem, asks: Boolean) -> Unit)? = null,
    private val gate: () -> ModGate?
) {
    /** 这一轮连着跳过的歌。[roundToken] 是跳过上一首以后接着放的那次请求，别的请求都是新的一轮 */
    private val refused = HashSet<String>()
    private var roundToken: Long? = null

    /** 不让放时返回 null，正在找的地址也不找了。[asks] 答完再看一次：等的工夫加入了房间，这首歌就由不得模组 */
    suspend fun <T : Any> unlessRefused(song: SongItem, asks: () -> Boolean, resolve: suspend () -> T): T? {
        val gate = gate()?.takeIf { it.asksBeforePlay && asks() } ?: return resolve()
        return coroutineScope {
            val answer = async { resolve() }
            if (gate.mayPlay(song) || !asks()) {
                answer.await()
            } else {
                answer.cancel()
                null
            }
        }
    }

    /**
     * 跳过 [song]，[advance] 换到下一首并返回新的请求。只在主线程用
     *
     * 随机播放会重新洗牌，所以记的是歌而不是次数：队列里每一首都被拒绝过，再往下只会没完没了地转圈
     */
    fun skip(song: SongItem, queue: List<SongItem>, requestToken: Long, advance: (wholeQueue: Boolean) -> Long) {
        if (requestToken != roundToken) refused.clear()
        refused += song.stableKey()
        val wholeQueue = queue.all { it.stableKey() in refused }
        if (wholeQueue) refused.clear()
        roundToken = advance(wholeQueue)
    }
}
