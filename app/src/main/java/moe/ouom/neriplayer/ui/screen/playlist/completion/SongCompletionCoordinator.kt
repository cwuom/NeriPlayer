package moe.ouom.neriplayer.ui.screen.playlist.completion

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence

/**
 * 进程级的批量补全会话，关掉面板或离开歌单都不会中断，再打开时接着看
 *
 * 几首一起做，做几首由用户定；听歌声时一起取音频，模型还是一首一首地算。
 * 没有用户点头，什么都不会写进歌曲
 */
@OptIn(DelicateCoroutinesApi::class)
class SongCompletionCoordinator(
    private val ports: SongCompletionPorts,
    private val scope: CoroutineScope
) {
    private val analyzer = SongCompletionAnalyzer(ports)
    private val sessionIds = AtomicLong()
    private val mutableSession = MutableStateFlow<SongCompletionSession?>(null)
    val session: StateFlow<SongCompletionSession?> = mutableSession.asStateFlow()

    /** 匹配途中也能改 */
    private val parallelism = MutableStateFlow(SongCompletionOptions().parallelism)

    @Volatile
    private var activeJob: Job? = null

    /** 上次用的选项，打开面板时照着填 */
    fun lastOptions(): SongCompletionOptions = ports.loadOptions() ?: SongCompletionOptions()

    fun start(songs: List<SongItem>, options: SongCompletionOptions): Boolean {
        val scoped = songs.inScope(options.scope).distinctBy { it.stableKey() }
        if (mutableSession.value?.busy == true || options.parts.isEmpty() || scoped.isEmpty()) return false
        ports.saveOptions(options)
        parallelism.value = options.parallelism
        NPLogger.i(TAG, "analysis started: songs=${scoped.size}, options=$options")
        activeJob?.cancel()
        val session = SongCompletionSession(
            id = sessionIds.incrementAndGet(),
            options = options,
            stage = SongCompletionStage.ANALYZING,
            items = scoped.map { SongCompletionItem(it.stableKey(), it) }
        )
        mutableSession.value = session
        // 还没轮到运行就被停下时，也要走完收尾，否则会话一直显示在忙
        activeJob = scope.launch(start = CoroutineStart.ATOMIC) { analyze(session) }
        return true
    }

    /** 找歌时停下会留着已经找到的；保存时停下会等手上这一批存完 */
    fun cancel() {
        if (mutableSession.value?.busy == true) activeJob?.cancel()
    }

    /** 只看哪一类 */
    fun show(filter: SongCompletionFilter) = mutableSession.update { it?.copy(filter = filter) }

    /** 马上生效，下次也照这个数来 */
    fun setParallelism(songs: Int) {
        parallelism.value = songs
        mutableSession.update { it?.copy(options = it.options.copy(parallelism = songs)) }
        mutableSession.value?.let { ports.saveOptions(it.options) }
    }

    fun dismiss() {
        if (mutableSession.value?.busy != true) mutableSession.value = null
    }

    fun setSelected(key: String, part: SongCompletionPart, selected: Boolean) = review(key) { item ->
        item.copy(selected = if (selected && part in item.offered) item.selected + part else item.selected - part)
    }

    fun setSelected(key: String, selected: Boolean) = review(key) { it.copy(selected = if (selected) it.offered else emptySet()) }

    fun setAllSelected(selected: Boolean) = mutableSession.update { current ->
        if (current?.stage != SongCompletionStage.REVIEW) return@update current
        current.copy(items = current.items.map { item ->
            if (item.phase == SongCompletionPhase.READY) item.copy(selected = if (selected) item.offered else emptySet()) else item
        })
    }

    /** 用户挑的歌词就是认可的，直接勾上 */
    fun chooseLyrics(key: String, index: Int) = review(key) { item ->
        if (index !in item.lyrics.indices) return@review item
        item.copy(lyricIndex = index).let { it.copy(selected = (it.selected + SongCompletionPart.LYRICS).intersect(it.offered)) }
    }

    /** 换成曲库里的另一首，歌词也跟着重新找，避免几部分来自不同的歌 */
    fun chooseTrack(key: String, index: Int) {
        var changed: SongCompletionItem? = null
        val current = mutableSession.value ?: return
        review(key, current.id) { item ->
            val chosen = item.tracks.getOrNull(index) ?: return@review item
            item.copy(
                tracks = item.tracks.toMutableList().also { it[index] = chosen.copy(confidence = EditableLyricMatchConfidence.HIGH) },
                trackIndex = index,
                lyrics = if (item.timesOwnLyrics) item.lyrics else emptyList(),
                lyricIndex = if (item.timesOwnLyrics) item.lyricIndex else 0,
                timing = item.timing.takeIf { item.timesOwnLyrics },
                coverSource = null
            ).let { it.copy(refreshing = it.looksUpLyrics) }.let { it.copy(selected = it.offered).readyIfOffered() }.also { changed = it }
        }
        val waiting = changed?.takeIf { it.refreshing } ?: return
        scope.launch {
            val found = analyzer.lyricsFor(waiting, current.options, current.listens)
            // 等的时候可能又换了一首，或者改过勾选，只补上歌词
            review(key, current.id) { item ->
                if (!item.refreshing || item.trackIndex != index) return@review item
                val filled = item.copy(
                    lyrics = found.lyrics, lyricIndex = found.lyricIndex, timing = found.timing, coverSource = found.coverSource, refreshing = false
                )
                filled.copy(selected = item.selected + filled.confidentParts().intersect(filled.offered - item.offered)).readyIfOffered()
            }
        }
    }

    fun save(): Boolean {
        val current = mutableSession.value ?: return false
        if (current.stage != SongCompletionStage.REVIEW || current.selectedCount == 0) return false
        NPLogger.i(TAG, "saving started: session=${current.id}, selected=${current.selectedCount}")
        mutableSession.value = current.copy(
            stage = SongCompletionStage.SAVING,
            cancelled = false,
            recent = emptyList(),
            // 没勾的歌不进入保存列表，进度才是对的
            items = current.items.map { it.copy(refreshing = false) }
        )
        activeJob = scope.launch(start = CoroutineStart.ATOMIC) { saveAll(current.id, current.items.filter { it.hasSelection }) }
        return true
    }

    fun retryFailed(): Boolean {
        val current = mutableSession.value ?: return false
        if (current.stage != SongCompletionStage.FINISHED || current.failedCount == 0) return false
        mutableSession.value = current.copy(
            stage = SongCompletionStage.REVIEW,
            items = current.items.map { item ->
                if (item.phase == SongCompletionPhase.FAILED) item.copy(phase = SongCompletionPhase.READY) else item.copy(selected = emptySet())
            }
        )
        return save()
    }

    private suspend fun analyze(session: SongCompletionSession) {
        try {
            val listens = session.options.timeWords && runCatchingNonCancellation { ports.canListen() }.getOrDefault(false)
            val songs = runCatchingNonCancellation { ports.withSaved(session.items.map { it.song }) }.getOrDefault(session.items.map { it.song })
            mutableSession.update { current ->
                if (current?.id != session.id) return@update current
                current.copy(listens = listens, items = current.items.mapIndexed { index, item -> item.copy(song = songs.getOrElse(index) { item.song }) })
            }
            // 分开排队，听得再慢也不耽误后面的歌先找出来
            val searches = SongCompletionLanes(parallelism)
            val ears = SongCompletionLanes(parallelism)
            coroutineScope {
                session.items.forEachIndexed { index, queued ->
                    launch {
                        val item = queued.copy(song = songs.getOrElse(index) { queued.song })
                        val found = searches.pass {
                            begin(session.id, listOf(item.key), SongCompletionPhase.SEARCHING)
                            analyzer.search(item, session.options, listens)
                        }
                        if (!analyzer.needsListening(found, listens)) {
                            val settled = analyzer.listen(found, listens)
                            update(session.id, setOf(item.key)) { settled }
                            return@launch
                        }
                        update(session.id, setOf(item.key)) { found.copy(phase = SongCompletionPhase.WAITING) }
                        ears.pass {
                            begin(session.id, listOf(item.key), SongCompletionPhase.LISTENING)
                            val heard = analyzer.listen(found, listens)
                            update(session.id, setOf(item.key)) { heard }
                        }
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            finishAnalysis(session.id, cancelled = true)
            throw cancellation
        }
        finishAnalysis(session.id, cancelled = false)
    }

    private fun finishAnalysis(sessionId: Long, cancelled: Boolean) {
        mutableSession.update { current ->
            if (current?.id != sessionId) return@update current
            current.copy(
                stage = SongCompletionStage.REVIEW,
                cancelled = cancelled,
                items = current.items.map(SongCompletionItem::interrupted)
            )
        }
        val phases = mutableSession.value?.takeIf { it.id == sessionId }?.items.orEmpty().groupingBy { it.phase }.eachCount()
        NPLogger.i(TAG, "analysis finished: session=$sessionId, cancelled=$cancelled, phases=$phases")
    }

    /** 歌单和同步记录每写一次都要过一遍全部内容，凑成一批一起写才快；分批是为了随时能停下 */
    private suspend fun saveAll(sessionId: Long, items: List<SongCompletionItem>) {
        try {
            for (batch in items.chunked(SAVE_BATCH)) {
                currentCoroutineContext().ensureActive()
                begin(sessionId, batch.map { it.key }, SongCompletionPhase.SAVING)
                val saved = withContext(NonCancellable) { store(batch) }
                update(sessionId, batch.mapTo(HashSet()) { it.key }) {
                    it.copy(phase = if (it.key in saved) SongCompletionPhase.SAVED else SongCompletionPhase.FAILED)
                }
            }
        } catch (cancellation: CancellationException) {
            finishSaving(sessionId, cancelled = true)
            throw cancellation
        }
        finishSaving(sessionId, cancelled = false)
    }

    /** 返回存好的；一首都没存成时再挨个试，免得一首有问题的歌拖累整批 */
    private suspend fun store(batch: List<SongCompletionItem>): Set<String> {
        val saved = attempt(batch)
        return if (saved.isEmpty() && batch.size > 1) batch.flatMapTo(HashSet()) { attempt(listOf(it)) } else saved
    }

    private suspend fun attempt(batch: List<SongCompletionItem>): Set<String> {
        val stored = runCatchingNonCancellation { ports.save(batch.map { it.song to it.completion() }) }
            .onFailure { NPLogger.w(TAG, "songs could not be saved: count=${batch.size}", it) }
            .getOrDefault(emptyList())
        return batch.filterIndexedTo(ArrayList()) { index, _ -> stored.getOrElse(index) { false } }.mapTo(HashSet()) { it.key }
    }

    private fun finishSaving(sessionId: Long, cancelled: Boolean) {
        mutableSession.update { current ->
            if (current?.id == sessionId) current.copy(stage = SongCompletionStage.FINISHED, cancelled = cancelled) else current
        }
        val finished = mutableSession.value?.takeIf { it.id == sessionId } ?: return
        NPLogger.i(TAG, "saving finished: session=$sessionId, cancelled=$cancelled, saved=${finished.savedCount}, failed=${finished.failedCount}")
        ports.notifyFinished(finished.savedCount, finished.failedCount)
    }

    /** 只在核对时改；[sessionId] 不为空时，迟到的结果不会落到后来的会话上 */
    private fun review(key: String, sessionId: Long? = null, change: (SongCompletionItem) -> SongCompletionItem) {
        mutableSession.update { current ->
            if (current?.stage != SongCompletionStage.REVIEW || sessionId != null && current.id != sessionId) return@update current
            current.changing(setOf(key)) { if (it.reviewable) change(it) else it }
        }
    }

    /** 轮到这些歌了，排到最前面 */
    private fun begin(sessionId: Long, keys: List<String>, phase: SongCompletionPhase) = mutableSession.update { current ->
        if (current?.id != sessionId) return@update current
        current.changing(keys.toHashSet()) { it.copy(phase = phase) }.copy(recent = keys + (current.recent - keys.toHashSet()))
    }

    private fun update(sessionId: Long, keys: Set<String>, change: (SongCompletionItem) -> SongCompletionItem) {
        mutableSession.update { current -> if (current?.id == sessionId) current.changing(keys, change) else current }
    }

    private fun SongCompletionSession.changing(keys: Set<String>, change: (SongCompletionItem) -> SongCompletionItem) =
        copy(items = items.map { if (it.key in keys) change(it) else it })

    internal companion object {
        /** 一起写进存储的歌数 */
        const val SAVE_BATCH = 25
        private const val TAG = "SongCompletion"
    }
}
