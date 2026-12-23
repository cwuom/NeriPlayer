package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.playback.PlayQueue
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingMode

/** [mode] 为 null 表示没在漫游 */
data class RoamingState(val mode: NeteaseRoamingMode? = null, val isStarting: Boolean = false)

/**
 * 私人漫游：选一种模式后一直放下去，队列快见底时自动补歌。
 *
 * 它只往普通队列里放歌。用户换了别的内容播放，队列里不再以它的歌为主，它就自己停下，不会往别人的队列里塞歌
 */
class RoamingStation internal constructor(
    private val scope: CoroutineScope,
    private val player: PlayerController,
    private val fetch: suspend (NeteaseRoamingMode) -> List<Song>
) {
    private val state = MutableStateFlow(RoamingState())
    private var refill: Job? = null

    /** 放进过队列的歌，用来去重，也用来判断队列还归不归自己 */
    private val given = LinkedHashSet<String>()

    fun observe(onChange: (RoamingState) -> Unit): Subscription = Subscription(scope.launch { state.collect { onChange(it) } })

    /** 拿到第一批就开始放，后面的边放边补 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun start(mode: NeteaseRoamingMode) = guarded {
        withContext(scope.coroutineContext[kotlin.coroutines.ContinuationInterceptor]!!) {
            if (player.room?.isActive == true) throw NeriException(ErrorKind.UNAVAILABLE, "roaming is off while listening together")
            val before = player.current.queue
            val previous = state.value
            state.value = RoamingState(mode, isStarting = true)
            try {
                val songs = collect(mode, emptySet())
                if (songs.isEmpty()) throw NeriException(ErrorKind.UNAVAILABLE, "roaming returned no songs")
                // 取歌的这段时间用户可能已经点了别的歌，不能再盖掉
                if (player.current.queue.songs != before.songs) return@withContext restore(previous)
                refill?.cancel()
                given.clear()
                given += songs.map { it.key }
                player.play(songs, startIndex = 0, shuffle = false)
                state.value = RoamingState(mode)
                refill = scope.launch { keepFilled(mode) }
            } catch (error: Throwable) {
                restore(previous)
                throw error
            }
        }
    }

    fun stop() {
        refill?.cancel()
        refill = null
        given.clear()
        state.value = RoamingState()
    }

    private fun restore(previous: RoamingState) {
        state.value = if (refill?.isActive == true) previous.copy(isStarting = false) else RoamingState()
    }

    private suspend fun keepFilled(mode: NeteaseRoamingMode) {
        while (true) {
            val queue = player.state.first { !it.queue.isOurs() || it.queue.remaining <= REFILL_AT }.queue
            if (!queue.isOurs()) break
            val more = try {
                collect(mode, given)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: NeriException) {
                emptyList()
            }
            if (!player.current.queue.isOurs()) break
            if (more.isEmpty()) {
                // 断网或暂时没有新歌，过一会儿再试，不能连着请求
                delay(RETRY_MS)
                continue
            }
            given += more.map { it.key }
            player.append(more)
        }
        refill = null
        given.clear()
        state.value = RoamingState()
    }

    /** 接口一次最多给三首，还可能和给过的重复 */
    private suspend fun collect(mode: NeteaseRoamingMode, known: Set<String>): List<Song> {
        val songs = LinkedHashMap<String, Song>()
        for (round in 1..MAX_ROUNDS) {
            fetch(mode).forEach { if (it.key !in known) songs[it.key] = it }
            if (songs.size >= BATCH || (songs.isNotEmpty() && known.isEmpty())) break
        }
        return songs.values.toList()
    }

    private val PlayQueue.remaining: Int get() = songs.size - 1 - index

    private fun PlayQueue.isOurs(): Boolean = songs.isNotEmpty() && songs.count { it.key in given } * 2 >= songs.size

    private companion object {
        const val REFILL_AT = 2
        const val BATCH = 3
        const val MAX_ROUNDS = 4
        const val RETRY_MS = 20_000L
    }
}
