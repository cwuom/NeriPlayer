package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.PlayQueue
import moe.ouom.neriplayer.kmp.playback.PlayerController

/** [mode] 为 null 表示没有在放 */
internal data class StationState<Mode : Any>(val mode: Mode? = null, val isStarting: Boolean = false)

/**
 * 一直放下去的电台：队列快见底时自动补歌。私人漫游和模组音源的电台都用它
 *
 * 它只往普通队列里放歌。用户换了别的内容播放，队列里不再以它的歌为主，它就自己停下，不会往别人的队列里塞歌。
 * 「不喜欢」名单里的歌不要。在房间里开的也按这个人的名单筛：那是他账号的推荐，还没进大家的队列。
 * [fetch] 还会收到这一轮已经在队列里的歌，刚开始时是空的。[accountOf] 变了或者变成 null，说明换了账号或者来源没了，也停下
 */
internal class SongStation<Mode : Any>(
    private val scope: CoroutineScope,
    private val player: PlayerController,
    private val dislikes: PlaybackDislikes,
    /** 放完这首就没有了，补来的歌又全被名单拦下。不说一声，看着像自己停了 */
    private val onAllDisliked: (Mode) -> Unit,
    private val accountOf: (Mode) -> String? = { "" },
    /** 一次最多往队列里放几首。在本机选歌时 [fetch] 会把能放的全给出来 */
    private val batchSize: Int = Int.MAX_VALUE,
    private val fetch: suspend (Mode, List<Song>) -> List<Song>
) {
    private val current = MutableStateFlow(StationState<Mode>())
    val state: StateFlow<StationState<Mode>> = current.asStateFlow()
    private var refill: Job? = null

    /** 正在补歌的那个。换一个的时候，它的歌还在放就继续补，等新的真的开始了才换掉 */
    private var playing: Mode? = null

    /** 每次开始和停下都加一，取歌回来时对不上，说明用户已经改了主意 */
    private var turn = 0

    /** 放进过队列的歌，用来去重，也用来判断队列还归不归自己 */
    private val given = LinkedHashSet<String>()

    /** 取到的一批新歌。名单拦下的单独记着，不算放过，解除以后还能再取到 */
    private inner class Batch {
        private val offered = LinkedHashMap<String, Song>()
        private var screening = dislikes.screen()
        var songs = emptyList<Song>()
            private set
        var held = emptyList<Song>()
            private set

        /** 一首都没剩下，是因为名单 */
        val isAllHeld: Boolean get() = songs.isEmpty() && held.isNotEmpty()

        /** 等 [fresh] 的时候名单可能变了，前几次取到的也跟着重新筛 */
        fun offer(fresh: List<Song>) {
            fresh.associateByTo(offered) { it.key }
            screening = dislikes.screen()
            val allowed = ArrayList<Song>()
            val blocked = ArrayList<Song>()
            for (song in offered.values) {
                // 够了就不再往下看，后面的还没轮到，不能算跳过
                if (allowed.size >= batchSize) break
                (if (screening.allows(song)) allowed else blocked) += song
            }
            songs = allowed
            held = blocked
        }

        /** 用上了，这时才算跳过了拦下的歌 */
        fun use() = dislikes.accept(screening, songs)
    }

    /** 拿到第一批就开始放，后面的边放边补。取歌的时候又停下或者换了一个，就当没有开始过 */
    suspend fun start(mode: Mode) = withContext(scope.coroutineContext[ContinuationInterceptor]!!) {
        if (player.room?.isActive == true) throw NeriException(ErrorKind.UNAVAILABLE, "stations are off while listening together")
        val before = player.current.queue
        val intent = player.intent
        val account = accountOf(mode) ?: throw NeriException(ErrorKind.UNAVAILABLE, "the station is not available")
        val mine = ++turn
        current.value = StationState(mode, isStarting = true)
        try {
            val batch = collect(mode, emptySet(), emptyList())
            if (turn != mine) return@withContext
            // 取歌的这段时间用户可能已经点了别的歌、切了歌，不能再盖掉；按了暂停、拔了耳机的不能再响。退出登录或者收回了权限也不再开始
            if (player.current.queue.songs != before.songs || player.intent != intent || accountOf(mode) != account) return@withContext settle()
            batch.use()
            val songs = batch.songs
            if (songs.isEmpty()) throw NeriException(if (batch.isAllHeld) ErrorKind.DISLIKED else ErrorKind.UNAVAILABLE, "the station returned no songs")
            refill?.cancel()
            given.clear()
            given += songs.map { it.key }
            player.play(songs, startIndex = 0, shuffle = false)
            playing = mode
            settle()
            refill = scope.launch { keepFilled(mode, account) }
        } catch (error: Throwable) {
            if (turn == mine) settle() else if (error !is CancellationException) return@withContext
            throw error
        }
    }

    fun stop() = stopExcept { false }

    /** 新的还没开始就停下时，歌还在放的那个只要 [keep] 认它就接着补 */
    fun stopExcept(keep: (Mode) -> Boolean) {
        turn++
        if (playing?.let(keep) != true) endRefill()
        settle()
    }

    /** 别的正要开始时，[drop] 认的那个不再等着接回来 */
    fun forget(drop: (Mode) -> Boolean) {
        if (playing?.let(drop) == true) endRefill()
    }

    private fun endRefill() {
        refill?.cancel()
        refill = null
        playing = null
        given.clear()
    }

    private fun settle() {
        current.value = StationState(playing)
    }

    private suspend fun keepFilled(mode: Mode, account: String) {
        var wait = RETRY_MS
        while (true) {
            // 把后面的歌标成不喜欢，能放的可能就不够了
            val queue = combine(player.state, dislikes.blocked) { state, _ -> state.queue }.first { !it.isOurs() || player.remainingIn(it) <= REFILL_AT }
            if (!queue.isOurs() || accountOf(mode) != account) break
            val blocked = dislikes.blocked.value
            val batch = try {
                collect(mode, given, queue.songs)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: NeriException) {
                // 登录失效了，再问多少遍都一样
                if (error.kind == ErrorKind.LOGIN_REQUIRED) break
                null
            }
            if (!player.current.queue.isOurs() || accountOf(mode) != account) break
            batch?.use()
            val more = batch?.songs.orEmpty()
            if (batch?.isAllHeld == true) {
                awaitChange(mode, batch.held, queue.current?.key)
                continue
            }
            if (more.isEmpty()) {
                // 断网或暂时没有新歌，过一会儿再试，越等越久；换了一首，或者名单里有放出来的，就马上再试，不能真的放到没歌。换成别的队列就不等了
                val song = queue.current?.key
                withTimeoutOrNull(wait) {
                    combine(player.state, dislikes.blocked) { state, now -> state.song?.key != song || !state.queue.isOurs() || !now.containsAll(blocked) }.first { it }
                }
                wait = (wait * 2).coerceAtMost(RETRY_LIMIT_MS)
                continue
            }
            wait = RETRY_MS
            given += more.map { it.key }
            player.append(more)
        }
        refill = null
        playing = null
        given.clear()
        // 新的正要开始时，显示的是它
        if (!current.value.isStarting) settle()
    }

    /** 全被名单拦下时，马上再取多半还是那些，还会又算一次跳过。换了一首、拦下的有放出来的，或者队列不归自己了才往下 */
    private suspend fun awaitChange(mode: Mode, held: List<Song>, song: String?) {
        var isTold = false
        combine(player.state, dislikes.blocked) { state, _ -> state.queue }.first { queue ->
            if (queue.current?.key != song || !queue.isOurs() || held.any { !dislikes.blocks(it) }) return@first true
            // 放完这首就没有了，说一声是名单拦的，不然看着像电台自己停了
            if (!isTold && player.remainingIn(queue) == 0) {
                isTold = true
                onAllDisliked(mode)
            }
            false
        }
    }

    /** 网易云的接口一次最多给三首，还可能和给过的重复 */
    private suspend fun collect(mode: Mode, known: Set<String>, queue: List<Song>): Batch {
        val batch = Batch()
        var last = emptySet<String>()
        for (round in 1..MAX_ROUNDS) {
            val fresh = try {
                fetch(mode, queue).filter { it.key !in known && it.blockedReason == null }
            } catch (error: NeriException) {
                // 名单拦得多就要多取几次，后面断网了，前面取到的照样能放。等的时候名单可能变了，再筛一遍
                batch.offer(emptyList())
                if (batch.songs.isEmpty() || error.kind == ErrorKind.LOGIN_REQUIRED) throw error
                break
            }
            batch.offer(fresh)
            val count = batch.songs.size
            if (count >= BATCH || (count > 0 && known.isEmpty())) break
            // 有的音源每次都给同一批，又都被名单拦着，再问也没有别的
            val keys = fresh.mapTo(HashSet()) { it.key }
            if (batch.isAllHeld && keys.isNotEmpty() && keys == last) break
            last = keys
        }
        return batch
    }

    private fun PlayQueue.isOurs(): Boolean = songs.isNotEmpty() && songs.count { it.key in given } * 2 >= songs.size

    private companion object {
        const val REFILL_AT = 2
        const val BATCH = 3
        const val MAX_ROUNDS = 4
        const val RETRY_MS = 20_000L
        const val RETRY_LIMIT_MS = 300_000L
    }
}
