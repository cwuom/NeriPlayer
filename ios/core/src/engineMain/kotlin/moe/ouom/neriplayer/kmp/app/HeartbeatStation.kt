package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.library.DislikeRelease
import moe.ouom.neriplayer.kmp.library.Dislikes
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.playback.PlayQueue
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription

data class HeartbeatState(
    val isStarting: Boolean = false,
    /** 每次拿不到推荐、只好按原队列继续时加一 */
    val shortages: Int = 0,
    /** 屏蔽次数用完、刚放回来的歌，界面提示后调用 [HeartbeatStation.consumeReleases] */
    val releases: List<DislikeRelease> = emptyList()
)

/**
 * 心动模式：根据正在放的歌和红心歌单，在它后面不断补上合口味的歌。
 *
 * 开没开、哪些歌是补进来的都记在播放队列里，重新打开应用还在。用户换了别的内容，队列会自己关掉它
 */
class HeartbeatStation internal constructor(
    private val scope: CoroutineScope,
    private val player: PlayerController,
    private val dislikes: Dislikes,
    /** 从一首歌出发取一页推荐 */
    private val fetch: suspend (seed: Song) -> List<Song>
) {
    private val state = MutableStateFlow(HeartbeatState())
    private var filling: Job? = null

    init {
        scope.launch {
            player.state.map { Triple(it.queue.heartbeat, it.song?.key, it.wantsToPlay) }.distinctUntilChanged().collect { (isOn, _, plays) ->
                // 重新打开应用时先不联网，等真的开始放再补
                if (!isOn) stopFilling() else if (plays) fillIfNeeded()
            }
        }
    }

    fun observe(onChange: (HeartbeatState) -> Unit): Subscription = Subscription(scope.launch { state.collect { onChange(it) } })

    /** 只有网易云的歌能当起点 */
    fun canStartFrom(song: Song?): Boolean = song?.platform == Platform.NETEASE

    /** 先打开，按钮马上有反应；一首推荐都拿不到时再关掉并抛错 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun start() = guarded {
        withContext(scope.coroutineContext[kotlin.coroutines.ContinuationInterceptor]!!) {
            // 一起听时放什么由房间决定，两个不能同时开
            if (!canStartFrom(player.current.song) || player.room?.isActive == true) throw NeriException(ErrorKind.UNAVAILABLE, "heartbeat needs a netease song")
            stopFilling()
            state.value = state.value.copy(isStarting = true)
            player.startHeartbeat()
            try {
                if (fill() == 0) throw NeriException(ErrorKind.UNAVAILABLE, "no heartbeat suggestions")
            } catch (error: Throwable) {
                if (player.current.queue.recommended.isEmpty()) player.stopHeartbeat()
                throw error
            } finally {
                state.value = state.value.copy(isStarting = false)
            }
        }
    }

    fun stop() {
        stopFilling()
        player.stopHeartbeat()
    }

    fun consumeReleases() {
        state.value = state.value.copy(releases = emptyList())
    }

    private fun stopFilling() {
        filling?.cancel()
        filling = null
    }

    private fun fillIfNeeded() {
        val queue = player.current.queue
        if (filling?.isActive == true || state.value.isStarting || !queue.needsMore) return
        if (!canStartFrom(queue.current)) return
        filling = scope.launch {
            val added = try {
                fill()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                0
            }
            // 换到下一首时会再试；队列里还有推荐就不用打扰用户
            if (added == 0 && player.current.queue.let { it.heartbeat && it.recommendedAhead == 0 }) {
                state.value = state.value.copy(shortages = state.value.shortages + 1)
            }
        }
    }

    private suspend fun fill(): Int {
        val seed = player.current.song ?: return 0
        val screening = dislikes.screen()
        val songs = collect(seed, player.current.queue.songs.mapTo(HashSet()) { it.key }, screening)
        // 等结果的时候关掉了、换歌了，这一批就不要了
        val now = player.current
        if (songs.isEmpty() || !now.queue.heartbeat || now.song?.key != seed.key) return 0
        player.addRecommendations(songs)
        val releases = screening.accept(songs)
        if (releases.isNotEmpty()) state.value = state.value.copy(releases = state.value.releases + releases)
        return songs.size
    }

    /** 接口一次最多给十首，接着用刚拿到的歌继续找，每首只当一次起点 */
    private suspend fun collect(first: Song, known: Set<String>, screening: Dislikes.Screening): List<Song> {
        val picked = LinkedHashMap<String, Song>()
        val seeds = arrayListOf(first)
        val used = hashSetOf(first.key)
        for (round in 1..MAX_ROUNDS) {
            val seed = seeds.removeLastOrNull() ?: break
            val page = try {
                fetch(seed)
            } catch (error: NeriException) {
                if (picked.isEmpty()) throw error
                break
            }
            for (song in page) {
                if (used.add(song.key)) seeds += song
                if (song.key in known || song.key in picked || !screening.allows(song)) continue
                picked[song.key] = song
                // 凑满后不能再看后面的，看一首就会记一次跳过
                if (picked.size >= BATCH) return picked.values.toList()
            }
        }
        return picked.values.toList()
    }

    private val PlayQueue.needsMore: Boolean get() = heartbeat && recommendedAhead <= REFILL_AT

    private companion object {
        const val BATCH = 30
        const val REFILL_AT = 3
        const val MAX_ROUNDS = 6
    }
}
