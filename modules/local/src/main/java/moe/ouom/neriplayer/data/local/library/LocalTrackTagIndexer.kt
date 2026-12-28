package moe.ouom.neriplayer.data.local.library

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalTagIndexProgress

/**
 * 在后台把曲库里还没读过标签的文件补进 [LocalTrackTagStore]
 *
 * 每次只处理最新一次请求的曲库；曲库变了就丢下旧任务，已经读到的结果留在缓存里不会白费
 */
class LocalTrackTagIndexer(
    private val store: LocalTrackTagStore,
    private val scope: CoroutineScope,
    private val readRecord: (SongItem) -> LocalTrackTagRecord?,
    private val modifiedAtOf: (SongItem) -> Long? = ::localSongModifiedAt,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
    private val catalog: LocalTrackCatalogFiller? = null
) {
    /** 故意不实现相等比较：曲库没变也要能再请求一次，否则重新打开页面时发现不了被改过的标签 */
    private class Request(val songs: List<SongItem>)

    private val requests = MutableStateFlow<Request?>(null)
    private val indexed = MutableStateFlow<Request?>(null)
    private val progressState = MutableStateFlow(LocalTagIndexProgress())
    private val started = AtomicBoolean(false)

    // 这次运行里打不开的文件不反复重试，下次启动再看（SD 卡可能只是暂时没挂载）
    private val unreadableKeys: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    @Volatile
    private var lastStaleCheck: ComparableTimeMark? = null

    val progress: StateFlow<LocalTagIndexProgress> = progressState.asStateFlow()

    fun request(songs: List<SongItem>) {
        requests.value = Request(songs)
        if (started.compareAndSet(false, true)) {
            scope.launch { requests.filterNotNull().collectLatest { index(it.songs); indexed.value = it } }
            // 单独排队：曲库一变就丢下的只是读文件，已经发出去的查询要等它回来，不然慢的时候会一直重发
            if (catalog != null) scope.launch { indexed.filterNotNull().collect { catalog.fill(it.songs) } }
        }
    }

    private suspend fun index(songs: List<SongItem>) {
        store.ensureLoaded()
        val startedAt = timeSource.markNow()
        val checkStale = lastStaleCheck?.let { it.elapsedNow() >= STALE_CHECK_INTERVAL } ?: true
        val pending = withContext(ioDispatcher) { pendingSongs(songs, checkStale) }
        if (pending.isEmpty()) {
            if (checkStale) lastStaleCheck = startedAt
            progressState.value = LocalTagIndexProgress()
            return
        }
        progressState.value = LocalTagIndexProgress(indexed = 0, total = pending.size)
        val batch = HashMap<String, LocalTrackTagRecord>()
        var indexed = 0
        var lastFlush = timeSource.markNow()
        try {
            pending.chunked(PARALLEL_READS).forEach { chunk ->
                coroutineScope {
                    chunk.map { (key, song) ->
                        async(ioDispatcher) { key to runCatching { readRecord(song) }.getOrNull() }
                    }.awaitAll()
                }.forEach { (key, record) ->
                    if (record == null) unreadableKeys += key else batch[key] = record
                }
                indexed += chunk.size
                // 每次写入都会让专辑和文件夹重新聚合一遍，攒够一批并隔开一点时间再写
                if (batch.size >= FLUSH_SIZE && lastFlush.elapsedNow() >= FLUSH_INTERVAL) {
                    store.putAll(HashMap(batch))
                    batch.clear()
                    lastFlush = timeSource.markNow()
                }
                progressState.value = LocalTagIndexProgress(indexed = indexed, total = pending.size)
                coroutineContext.ensureActive()
            }
            // 整轮读完才算检查过：中途被新请求打断时，剩下的过期文件要留给下一轮
            if (checkStale) lastStaleCheck = startedAt
        } finally {
            withContext(NonCancellable) {
                store.putAll(batch)
                store.persist()
            }
            progressState.value = LocalTagIndexProgress()
        }
    }

    private fun pendingSongs(songs: List<SongItem>, checkStale: Boolean): List<Pair<String, SongItem>> {
        val records = store.records.value
        val seen = HashSet<String>(songs.size)
        val pending = ArrayList<Pair<String, SongItem>>()
        songs.forEach { song ->
            val key = localTrackTagKey(song) ?: return@forEach
            if (!seen.add(key)) return@forEach
            val record = records[key]
            val needsRead = when {
                key in unreadableKeys -> false
                record == null -> true
                !checkStale -> false
                else -> modifiedAtOf(song).let { modifiedAt -> modifiedAt != null && modifiedAt != record.modifiedAtMs }
            }
            if (needsRead) pending += key to song
        }
        // 记录比这次要的多出一大截时才清理：“已下载”里的歌不一定在曲库里，只在按曲序排序时才来请求，
        // 清得太勤的话它们每次都要重新读一遍文件
        if (seen.isNotEmpty() && records.size > seen.size * 2 + PRUNE_SLACK) store.retainOnly(seen)
        return pending
    }

    private companion object {
        const val PARALLEL_READS = 3
        const val FLUSH_SIZE = 24
        const val PRUNE_SLACK = 4_096
        val FLUSH_INTERVAL = 600.milliseconds
        val STALE_CHECK_INTERVAL = 2.minutes
    }
}
