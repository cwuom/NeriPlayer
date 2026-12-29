package moe.ouom.neriplayer.core.player.heartbeat

import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.queue.policy.NoQueueSkips
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.queue.policy.QueueSkips
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot

private const val TAG = "NERI-Dislikes"

/**
 * 「不喜欢」名单对播放队列和电台的作用
 *
 * 心动模式补歌自己会看名单，这里管另外两处：电台补歌不要名单里的歌，切歌时跳过它们。
 * 用户自己点的那一首照常播放，歌单和队列的内容都不改
 */
class PlaybackDislikes(
    entries: Flow<List<DislikeEntry>>,
    enabled: Flow<Boolean>,
    private val scope: CoroutineScope,
    private val record: DislikeOutcomeRecorder,
    /** 和别人一起听时队列是大家的，不能按一个人的名单跳 */
    private val queueIsShared: () -> Boolean,
    private val onReleased: (SongItem, DislikeEntry) -> Unit,
    /** 拦着的歌变了，之前算好的下一首可能不对了 */
    private val onBlockingChanged: () -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val rules = MutableStateFlow(dislikeRulesOf(emptyList()))

    /** 名单或开关变了就换一个值 */
    val changes: StateFlow<Any> = rules.asStateFlow()

    init {
        scope.launch {
            var blocking = emptySet<Pair<String, DislikeKind>>()
            combine(entries, enabled) { list, on -> if (on) list else emptyList() }.collect { list ->
                rules.value = dislikeRulesOf(list)
                val now = nowMs()
                val next = list.filter { it.isBlockingAt(now) }.mapTo(HashSet()) { it.key to it.kind }
                if (next != blocking) {
                    blocking = next
                    onBlockingChanged()
                }
            }
        }
    }

    fun blocks(song: SongItem): Boolean = rules.value.blocking(song, nowMs()) != null

    fun screen(): DislikeScreening = DislikeScreening(rules.value, nowMs())

    /** 在后台记下 [screening] 的结果，次数用完、这次放回来的歌提示一次 */
    fun accept(screening: DislikeScreening, songs: List<SongItem>) {
        scope.launch {
            val released = try {
                screening.accept(songs, record)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NPLogger.w(TAG, "记录跳过次数失败", error)
                emptyList()
            }
            released.forEach { (song, entry) -> onReleased(song, entry) }
        }
    }

    /** 整个队列都在名单里时一首也不跳：只能是用户自己选来听的，跳的话放完一首就停了 */
    fun skipsIn(queue: List<SongItem>): QueueSkips {
        val current = rules.value
        if (current.isEmpty || queueIsShared()) return NoQueueSkips
        val now = nowMs()
        val blocked: QueueSkips = { at -> queue.getOrNull(at)?.let { current.blocking(it, now) } != null }
        return if (queue.indices.all(blocked)) NoQueueSkips else blocked
    }

    /** 从 [before] 的当前位置换到了 [after] 的当前位置。随机播放绕回开头时会重新洗牌，两个队列的顺序可能不同 */
    fun onAdvanced(before: PlayerQueueSnapshot, after: PlayerQueueSnapshot) {
        if (rules.value.isEmpty || queueIsShared()) return
        val from = before.currentIndex
        val to = after.currentIndex
        val passed = if (before.playlist == after.playlist) {
            PlayerQueueNavigationOwner.passedOver(before.playlist.size, from, to).map(before.playlist::get)
        } else {
            before.playlist.drop(from + 1) + after.playlist.take(to)
        }
        onPassed(passed, after.playlist.getOrNull(to))
    }

    private fun onPassed(passed: List<SongItem>, playing: SongItem?) {
        val screening = screen()
        passed.forEach(screening::allows)
        // 整个队列都在名单里时会照常播放一首拦着的歌，这一首没有被跳过
        val released = listOfNotNull(playing?.takeUnless(::blocks))
        released.forEach(screening::allows)
        accept(screening, released)
    }

    /** 播放整个列表时从哪一首开始。名单里的歌不当第一首，除非整个列表都是 */
    fun startIndexOf(songs: List<SongItem>, shuffled: Boolean, random: Random = Random): Int {
        if (songs.isEmpty()) return 0
        val skips = skipsIn(songs)
        if (shuffled) return songs.indices.filterNot(skips).random(random)
        val first = songs.indices.first { !skips(it) }
        if (first > 0) onPassed(songs.take(first), songs[first])
        return first
    }

    companion object {
        /** 由 `app` 启动时装上；没装上时什么都不跳 */
        @Volatile
        var installed: PlaybackDislikes? = null
    }
}

/** 从这个队列切歌时要跳过哪些位置 */
fun queueSkipsIn(queue: List<SongItem>): QueueSkips = PlaybackDislikes.installed?.skipsIn(queue) ?: NoQueueSkips

/** 「播放全部」和「随机播放」从 [songs] 的哪一首开始，见 [PlaybackDislikes.startIndexOf] */
fun playAllStartIndex(songs: List<SongItem>, shuffled: Boolean): Int =
    PlaybackDislikes.installed?.startIndexOf(songs, shuffled) ?: if (shuffled && songs.isNotEmpty()) songs.indices.random() else 0
