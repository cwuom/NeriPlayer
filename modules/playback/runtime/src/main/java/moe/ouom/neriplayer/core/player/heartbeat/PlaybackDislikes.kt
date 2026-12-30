package moe.ouom.neriplayer.core.player.heartbeat

import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.queue.heartbeat.DislikeRuleIndex
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.core.player.queue.policy.NoQueueSkips
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.queue.policy.QueueSkips
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot

private const val TAG = "NERI-Dislikes"
private const val RANDOM_START_TRIES = 16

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
    /** 拦着的歌变了，之前算好的下一首可能不对了，参数是有没有多拦。歌曲信息改了、因此换了下一首时也要调用 */
    val onBlockingChanged: (more: Boolean) -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    @Volatile
    private var rules = dislikeRulesOf(emptyList())
    private val blockedKeys = MutableStateFlow(emptySet<Pair<String, DislikeKind>>())

    /** 正拦着哪些歌和歌手，按编号记的歌手另有一个名字键。只有次数变了而还拦着时，它不变 */
    val blocked: StateFlow<Set<Pair<String, DislikeKind>>> = blockedKeys.asStateFlow()

    @Volatile
    private var lastQueue: QueueBlocks? = null

    @Volatile
    private var opening: Opening? = null

    init {
        scope.launch {
            combine(entries, enabled) { list, on -> if (on) list else emptyList() }.collectLatest { list ->
                rules = dislikeRulesOf(list)
                // 按天数屏蔽的到期时名单本身不会变，要自己等着
                while (true) {
                    val now = nowMs()
                    publishBlocked(list, now)
                    val deadline = rules.nextDeadline(now)
                    if (deadline == Long.MAX_VALUE) return@collectLatest
                    delay(deadline - now)
                }
            }
        }
    }

    private fun publishBlocked(list: List<DislikeEntry>, now: Long) {
        // 直接按名字记的歌手拦得更多，有编号的歌也拦，所以要和按编号记的名字键分开
        val next = list.filter { it.isBlockingAt(now) }.flatMapTo(HashSet()) { entry ->
            listOfNotNull(entry.key, entry.numberedArtistNameKey?.let { "title:$it" }).map { it to entry.kind }
        }
        val previous = blockedKeys.value
        if (next == previous) return
        blockedKeys.value = next
        onBlockingChanged(!previous.containsAll(next))
    }

    fun blocks(song: SongItem): Boolean = rules.blocking(song, nowMs()) != null

    /** 筛一批歌。取歌要走网络，期间名单可能变了，所以每首歌都按那一刻的名单筛 */
    fun screen(): DislikeScreening = DislikeScreening({ rules }, nowMs)

    /** 在后台记下 [screening] 的结果，次数用完、这次放回来的歌提示一次 */
    fun accept(screening: DislikeScreening, songs: List<SongItem>) {
        scope.launch { writeBack(screening, songs) }
    }

    private suspend fun writeBack(screening: DislikeScreening, songs: List<SongItem>) {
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

    /** 整个队列都在名单里时一首也不跳：只能是用户自己选来听的，跳的话放完一首就停了 */
    fun skipsIn(queue: List<SongItem>): QueueSkips {
        val current = rules
        if (current.isEmpty || queueIsShared()) return NoQueueSkips
        val now = nowMs()
        val blocks = lastQueue?.takeIf { it.covers(queue, current, now) } ?: QueueBlocks(queue, current, now).also { lastQueue = it }
        return blocks.skips
    }

    /** 队列和名单都没变时不重新判。拖动封面的每一帧都会问，队列可能有上万首 */
    private class QueueBlocks(
        private val queue: List<SongItem>,
        private val rules: DislikeRuleIndex<DislikeEntryRule>,
        private val from: Long,
    ) : QueueSkips {
        /** 到这一刻有规则到期，要重新判 */
        private val until = rules.nextDeadline(from)
        private val known = arrayOfNulls<Boolean>(queue.size)
        val skips: QueueSkips by lazy { if (queue.indices.all(this)) NoQueueSkips else this }

        fun covers(queue: List<SongItem>, rules: DislikeRuleIndex<DislikeEntryRule>, now: Long): Boolean =
            queue === this.queue && queue.size == known.size && rules === this.rules && now in from until until

        override fun invoke(at: Int): Boolean {
            if (at !in known.indices) return false
            return known[at] ?: (rules.blocking(queue[at], from) != null).also { known[at] = it }
        }
    }

    /** 从 [before] 的当前位置换到了 [after] 的当前位置。随机播放绕回开头时会重新洗牌，两个队列的顺序可能不同 */
    fun onAdvanced(before: PlayerQueueSnapshot, after: PlayerQueueSnapshot) {
        if (idle()) return
        val from = before.currentIndex
        val to = after.currentIndex
        val passed = if (before.playlist == after.playlist) {
            PlayerQueueNavigationOwner.passedOver(before.playlist.size, from, to).map(before.playlist::get)
        } else {
            before.playlist.drop(from + 1) + after.playlist.take(to)
        }
        onPassed(passed, after.playlist.getOrNull(to))
    }

    /**
     * 后面没有要放的歌，[queue] 放到这里停下了。紧跟着的那几首也轮到过，不算的话排在最后的歌次数永远用不完
     *
     * 再往后的不算：模组把能放的都拒绝以后，可能是绕了一圈才停下的，那些已经算过
     */
    fun onFinished(queue: PlayerQueueSnapshot) {
        val passed = (queue.currentIndex + 1..queue.playlist.lastIndex).takeWhile(skipsIn(queue.playlist))
        if (passed.isNotEmpty()) onPassed(passed.map(queue.playlist::get), playing = null)
    }

    /** 睡眠定时停下了。等列表放完才停的，和 [onFinished] 是一回事；只等这一首的，后面的歌还没轮到 */
    fun onTimerStopped(mode: SleepTimerMode, queue: PlayerQueueSnapshot) {
        if (mode == SleepTimerMode.FINISH_PLAYLIST) onFinished(queue)
    }

    /** 往回切到了 [song]。往回时越过的歌不算跳过，但它刚放回来的话要提示 */
    fun onReturned(song: SongItem?) {
        if (!idle()) onPassed(emptyList(), song)
    }

    /** 拿走 [startIndexOf] 刚选好的开头。每次要播放列表时都拿，没播成的不会算到下一次头上 */
    internal fun takeOpening(): Opening? = opening.also { opening = null }

    /** 一个列表从 [song] 开始放了。是 [chosen] 选的开头时，前面越过的歌这时才算跳过：选好以后用户还可能取消 */
    internal fun onStarting(song: SongItem, chosen: Opening?) {
        if (chosen != null && !idle() && HeartbeatSongIdentity.identityKey(song) == chosen.songKey) onPassed(chosen.passed, song)
    }

    private fun idle(): Boolean = rules.isEmpty || queueIsShared()

    /** 正在放的那首删掉以后，接着放 [queue] 的当前这首。原来排在后面的歌从 [following] 开始，都不能放才会往前找 */
    fun onRemoved(queue: PlayerQueueSnapshot, following: Int) {
        if (idle()) return
        val to = queue.currentIndex.takeIf { it >= following } ?: queue.playlist.size
        onPassed(queue.playlist.take(to).drop(following), queue.playlist.getOrNull(queue.currentIndex))
    }

    /** 按切歌这一刻的名单算。越过的可能有上万首，不在主线程判 */
    private fun onPassed(passed: List<SongItem>, playing: SongItem?) {
        val current = rules
        val now = nowMs()
        scope.launch {
            val screening = DislikeScreening({ current }, { now })
            passed.forEach(screening::allows)
            // 整个队列都在名单里时会照常播放一首拦着的歌，这一首没有被跳过
            val released = listOfNotNull(playing?.takeIf { current.blocking(it, now) == null })
            released.forEach(screening::allows)
            writeBack(screening, released)
        }
    }

    /** 播放整个列表时从哪一首开始。名单里的歌不当第一首，除非整个列表都是 */
    fun startIndexOf(songs: List<SongItem>, shuffled: Boolean, random: Random = Random): Int {
        if (songs.isEmpty()) return 0
        // 界面上的列表可能原地改过，不能沿用上次判过的
        val blocks: QueueSkips = if (idle()) NoQueueSkips else QueueBlocks(songs, rules, nowMs())
        val first = if (shuffled) randomStart(songs.indices, blocks, random) else songs.indices.firstOrNull { !blocks(it) } ?: 0
        opening = Opening(HeartbeatSongIdentity.identityKey(songs[first]), if (shuffled) emptyList() else songs.take(first))
        return first
    }

    /** 名单通常只拦几首，随手抽几次就能抽到能放的，不用把上万首都判一遍。抽中的机会对每首能放的歌都一样 */
    private fun randomStart(positions: IntRange, blocks: QueueSkips, random: Random): Int {
        repeat(RANDOM_START_TRIES) { positions.random(random).let { if (!blocks(it)) return it } }
        return positions.filterNot(blocks).ifEmpty { positions.toList() }.random(random)
    }

    /** [startIndexOf] 选好的开头，和它前面越过的歌 */
    internal class Opening(val songKey: String, val passed: List<SongItem>)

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
