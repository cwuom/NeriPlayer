package moe.ouom.neriplayer.kmp.app

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.kmp.library.DislikeRules
import moe.ouom.neriplayer.kmp.library.Dislikes
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.netease.runCatchingApi
import moe.ouom.neriplayer.kmp.playback.NoSkips
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.QueueFilter
import moe.ouom.neriplayer.kmp.playback.QueueSkips

/**
 * 「不喜欢」名单对播放队列和电台的作用：切歌时跳过里面的歌，电台补歌也不要它们。
 *
 * 用户可以在播放设置里关掉，关掉以后当作名单是空的。心动模式总是按名单来，它自己去问 [Dislikes]
 */
internal class PlaybackDislikes(
    private val dislikes: Dislikes, private val player: PlayerController, private val scope: CoroutineScope, private val now: () -> Long
) : QueueFilter {
    @Volatile
    private var rules = NOTHING
    private val blockedNow = MutableStateFlow(emptySet<Pair<DislikeKind, String>>())

    /** 正拦着哪些歌和歌手。只有次数变了而还拦着时，它不变 */
    val blocked: StateFlow<Set<Pair<DislikeKind, String>>> = blockedNow.asStateFlow()

    @Volatile
    private var latest: QueueBlocks? = null

    init {
        player.filter = this
        scope.launch {
            val isOn = player.optionChanges.map { it.skipsDisliked }.distinctUntilChanged()
            combine(dislikes.rules, isOn) { list, on -> if (on) list else NOTHING }.collectLatest(::follow)
        }
    }

    private suspend fun follow(list: DislikeRules) {
        rules = list
        while (true) {
            val time = now()
            val next = list.entries.filter { it.isBlockingAt(time) }.mapTo(HashSet()) { it.kind to it.key }
            if (next != blockedNow.value) {
                blockedNow.value = next
                player.onFilterChanged()
            }
            // 按天数的到期时名单本身不会变，要自己等着
            val deadline = list.nextDeadline(time)
            if (deadline == Long.MAX_VALUE) return
            delay(deadline - time)
        }
    }

    fun blocks(song: Song): Boolean = rules.blocking(song, now()) != null

    /** 等到 [held] 里有放出来的 */
    suspend fun awaitRelease(held: Collection<Song>) {
        blocked.first { held.any { !blocks(it) } }
    }

    /** 筛一批电台或者模组给的歌，用上以后交给 [accept] */
    fun screen(): Dislikes.Screening = dislikes.screen(::rules, now)

    /** 在后台记下 [screening] 拦下了谁，[songs] 是用上的。没记上不影响播放 */
    fun accept(screening: Dislikes.Screening, songs: List<Song>) {
        scope.launch { runCatchingApi { screening.accept(songs) } }
    }

    override fun skipsIn(songs: List<Song>): QueueSkips {
        val current = rules
        if (current.isEmpty) return NoSkips
        val time = now()
        val blocks = latest?.takeIf { it.covers(songs, current, time) } ?: QueueBlocks(songs, current, time).also { latest = it }
        return blocks.skips
    }

    override fun onPassed(passed: List<Song>, playing: Song?) {
        val current = rules
        if (current.isEmpty) return
        val time = now()
        val screening = dislikes.screen({ current }, { time })
        passed.forEach(screening::allows)
        // 整个队列都在名单里时会照常放一首拦着的，它没有被跳过
        val used = listOfNotNull(playing?.takeIf { current.blocking(it, time) == null })
        used.forEach(screening::allows)
        accept(screening, used)
    }

    /** 队列和名单都没变时不重新判。拖动封面的每一帧都会问，队列可能有上万首 */
    private class QueueBlocks(private val songs: List<Song>, private val rules: DislikeRules, private val from: Long) : QueueSkips {
        /** 到这一刻有条目到期，要重新判 */
        private val until = rules.nextDeadline(from)
        private val known = ByteArray(songs.size)

        /** 整个队列都在名单里时一首也不跳：只能是用户自己选来听的，跳的话放完一首就停了 */
        val skips: QueueSkips by lazy { if (songs.indices.all(this)) NoSkips else this }

        fun covers(songs: List<Song>, rules: DislikeRules, now: Long): Boolean = songs === this.songs && rules === this.rules && now in from until until

        override fun invoke(at: Int): Boolean {
            if (known[at] == UNKNOWN) known[at] = if (rules.blocking(songs[at], from) == null) PLAYED else SKIPPED
            return known[at] == SKIPPED
        }
    }

    private companion object {
        val NOTHING = DislikeRules(emptyList())
        const val UNKNOWN: Byte = 0
        const val PLAYED: Byte = 1
        const val SKIPPED: Byte = 2
    }
}
