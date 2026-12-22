package moe.ouom.neriplayer.core.player.playback.start

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate

/** 播放前问模组放不放。边问边找播放地址，允许播放时听歌的人不用多等 */
internal class ModPlaybackGate(private val gate: () -> ModGate?) {
    private val refusedInRow = AtomicInteger()

    /** 不让放时返回 null，正在找的地址也不找了 */
    suspend fun <T : Any> unlessRefused(song: SongItem, asks: Boolean, resolve: suspend () -> T): T? {
        val gate = gate()?.takeIf { asks && it.asksBeforePlay } ?: return resolve()
        return coroutineScope {
            val answer = async { resolve() }
            if (gate.mayPlay(song)) {
                refusedInRow.set(0)
                answer.await()
            } else {
                answer.cancel()
                null
            }
        }
    }

    /** 连着拒绝的次数到了 [queueSize]，再往下只会没完没了地转圈 */
    fun refusedWholeQueue(queueSize: Int): Boolean {
        if (refusedInRow.incrementAndGet() < queueSize) return false
        refusedInRow.set(0)
        return true
    }
}
