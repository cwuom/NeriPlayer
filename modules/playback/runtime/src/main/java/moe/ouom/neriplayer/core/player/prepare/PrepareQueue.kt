package moe.ouom.neriplayer.core.player.prepare

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem

/** 排队等着预处理的歌；第一次用到时才读盘，所以都要在后台线程上调用 */
internal class PrepareQueue(private val files: PrepareQueueFiles, private val limit: Int = MAX_SONGS) {
    private var tasks: List<PrepareTask> = emptyList()
    private var at = PreparePosition()
    private var loaded = false

    /** 留着以后做的里面，哪几首只差模型。不存盘：重新打开以后本来就会马上再试 */
    private var lacking = emptySet<Int>()

    private val mutableProgress = MutableStateFlow(PrepareProgress())
    val progress: StateFlow<PrepareProgress> = mutableProgress.asStateFlow()

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        val (stored, position) = files.read()
        tasks = stored
        at = position
        publish()
    }

    /** 接在没做完的后面；已经在排队的歌只补上新选的项目。一次最多排 [limit] 首，后面的不要 */
    @Synchronized
    fun add(added: List<PrepareTask>): PrepareAdmission {
        load()
        val left = tasks.drop(at.next) + at.deferred.map(tasks::get)
        val merged = LinkedHashMap<String, PrepareTask>()
        (left + added).forEach { task ->
            merged.merge(task.song.stableKey(), task) { queued, again ->
                if (queued.items.containsAll(again.items)) queued else PrepareTask(again.song, queued.items + again.items)
            }
        }
        at = if (left.isEmpty()) PreparePosition() else PreparePosition(before = finished, failed = at.failed)
        lacking = emptySet()
        tasks = merged.values.take(limit)
        files.write(tasks, at)
        // 正在做的那首还在做，面板上不能变成停着的样子
        publish(mutableProgress.value.song, mutableProgress.value.hold)
        val asked = added.mapTo(HashSet()) { it.song.stableKey() }
        val accepted = merged.keys.take(limit).count(asked::contains)
        return PrepareAdmission(accepted, refused = asked.size - accepted)
    }

    /** 网络可以用了，把跳过去的重新排上 */
    @Synchronized
    fun retryDeferred() {
        load()
        if (at.deferred.isNotEmpty()) add(emptyList())
    }

    @Synchronized
    fun next(): PrepareTask? {
        load()
        return tasks.getOrNull(at.next).also { publish(song = it?.song) }
    }

    /** 处理途中名单被清掉，或者这首歌又加了别的项目时，不算做完 */
    @Synchronized
    fun finish(task: PrepareTask, outcome: PrepareOutcome) {
        if (tasks.getOrNull(at.next) !== task) return
        if (outcome == PrepareOutcome.NEEDS_MODEL) lacking = lacking + at.next
        at = at.copy(
            next = at.next + 1,
            deferred = if (outcome.comesLater) at.deferred + at.next else at.deferred,
            failed = if (outcome == PrepareOutcome.FAILED) at.failed + 1 else at.failed
        )
        files.write(at)
        publish(song = tasks.getOrNull(at.next)?.song)
    }

    @Synchronized
    fun hold(reason: PrepareHold) = publish(hold = reason)

    /** 停着不做了，名单还留着 */
    @Synchronized
    fun rest() = publish()

    @Synchronized
    fun clear() {
        loaded = true
        tasks = emptyList()
        at = PreparePosition()
        lacking = emptySet()
        files.clear()
        publish()
    }

    private val finished: Int get() = at.before + at.next - at.deferred.size

    private fun publish(song: SongItem? = null, hold: PrepareHold? = null) {
        mutableProgress.value = PrepareProgress(
            total = at.before + tasks.size,
            finished = finished,
            failed = at.failed,
            waitingForNetwork = at.deferred.size - lacking.size,
            waitingForModel = lacking.size,
            song = song,
            hold = hold,
            upcoming = tasks.drop(if (song == null) at.next else at.next + 1).take(UPCOMING).map(PrepareTask::song)
        )
    }

    companion object {
        private const val UPCOMING = 3

        /** 对齐结果最多存这么多份，再多就会把前面刚算好的挤掉 */
        const val MAX_SONGS = 2_000
    }
}
