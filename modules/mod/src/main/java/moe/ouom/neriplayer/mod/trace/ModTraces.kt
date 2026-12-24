package moe.ouom.neriplayer.mod.trace

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.intOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.primitive
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl

/** 应用叫模组做的一件事，它期间提出的请求都算在这件事头上 */
internal class TraceCause(val name: String, val trial: Boolean)

/** 放在协程上下文里，表示这是连进来的 AI 工具在试运行，记录里要和用户自己点的分开 */
internal object TraceTrial : CoroutineContext.Element, CoroutineContext.Key<TraceTrial> {
    override val key: CoroutineContext.Key<*> get() = this
}

/**
 * 模组的执行轨迹：它被叫去做了什么，自己又做了什么
 *
 * 模组和应用之间的每一次来往都经过 [ModRuntime][moe.ouom.neriplayer.mod.runtime.ModRuntime]，在那里顺手记一笔，新增的接口和钩子不用另外加代码。
 * 每个模组只留最近的一小段在内存里，用到才占地方，停用就放掉；其中改动、拒绝、新网站和权限变化，
 * 等应用退到后台或模组停下来时才写进磁盘。内容、网址参数和登录信息从不记录，模组读不到也改不了这份记录
 */
class ModTraces internal constructor(
    private val file: TraceFile,
    private val scope: CoroutineScope,
    private val find: (modId: String) -> InstalledMod?,
    private val playlistTitle: suspend (id: String) -> String?,
    private val now: () -> Long,
    private val nanoTime: () -> Long = System::nanoTime
) {
    private class Log {
        val recent = TraceList(MAX_RECENT)
        val lasting = TraceList(MAX_LASTING, TraceList::crowded)
        val hosts = HashSet<String>()
        val titles = HashMap<TracePlaylist, String>()
        @Volatile
        var unsaved = false
    }

    private val logs = ConcurrentHashMap<String, Log>()
    private val changes = AtomicInteger()

    /** 取出内存里的到写进磁盘是一个整体，清空不能插在中间，不然清掉的又会写回去 */
    private val writing = Mutex()

    /** 每次打开应用从不同的地方数起，不会和写进磁盘的那些重号 */
    private val ids = AtomicLong(Random.nextLong(Long.MAX_VALUE / 2))

    // ---------- 记录 ----------

    /** 应用叫模组做一件事并等它回答 */
    internal suspend fun call(modId: String, cause: TraceCause, value: JsonElement, run: suspend () -> JsonElement): JsonElement {
        val draft = TraceSubject.read(TraceKind.Call, cause.name, value, permissionOf(cause.name)).copy(trial = cause.trial, since = now())
        return during(modId, { draft }) { run() }
    }

    /** 应用通知模组一声 */
    internal fun event(modId: String, name: String, value: JsonElement) =
        add(modId, TraceSubject.read(TraceKind.Event, name, value, permissionOf(name)).at(now()))

    /**
     * 模组让应用做一件事
     *
     * [run] 在核对过权限、动手之前调用 `allowed`，这时才去查歌单叫什么。被拒绝的只留下模组自己给的编号
     */
    internal suspend fun request(
        modId: String, operation: String, permission: ModPermission?, value: JsonElement, cause: TraceCause?,
        run: suspend (allowed: suspend () -> Unit) -> JsonElement
    ): JsonElement {
        var draft = TraceSubject.read(TraceKind.Request, operation.take(MAX_NAME_CHARS), value, permission)
            .copy(cause = cause?.name, trial = cause?.trial == true, since = now())
        val playlist = if (draft.subject == null) TraceSubject.playlist(operation, value) else null
        if (playlist != null) draft = draft.copy(subject = playlist.id)
        val answer = during(modId, { draft }) {
            run {
                val title = playlist?.let { titleOf(modId, it) }
                if (title != null) draft = draft.copy(subject = title, local = playlist.platform == null)
            }
        }
        remember(modId, TraceSubject.titlesIn(operation, value, answer))
        return answer
    }

    /** 应用按模组给的地址去取歌曲文件或封面 */
    internal inline fun <T> media(modId: String, url: HttpUrl, run: () -> T): T {
        val draft = TraceEntry(TraceKind.Media, MEDIA, permission = ModPermission.Network.id, subject = TraceSubject.hostOf(url), since = now())
        return during(modId, { draft }, run)
    }

    /** 对方让它转去了另一个网站 */
    internal fun moved(modId: String, url: HttpUrl) = add(
        modId, TraceEntry(TraceKind.Request, REDIRECT, permission = ModPermission.Network.id, subject = TraceSubject.hostOf(url)).at(now())
    )

    /** 用户或应用对它做的事，它没在运行也要记下 */
    internal fun note(modId: String, name: String, permission: ModPermission? = null, subject: String? = null, items: Int = 0) {
        val entry = TraceEntry(TraceKind.App, name, permission = permission?.id, subject = subject, items = items).at(now())
        // 和停用时放掉内存的那一步互斥，不然刚记下的可能跟着一起没了
        logs.compute(modId) { _, log -> (log ?: Log()).also { put(it, entry) } }
        if (find(modId)?.running != true) scope.launch { save(modId) }
    }

    /** [draftOf] 等做完才看，对着什么做的可能中途才知道 */
    private inline fun <T> during(modId: String, draftOf: () -> TraceEntry, run: () -> T): T {
        val began = nanoTime()
        val answer = try {
            run()
        } catch (error: Throwable) {
            add(modId, failed(modId, draftOf(), error).took(nanoTime() - began))
            throw error
        }
        val draft = draftOf()
        val status = if (draft.name == FETCH) TraceProblem.ofStatus((answer as? JsonElement)?.primitive("status")?.intOrNull) else null
        val result = if (status == null) draft else draft.copy(result = TraceResult.Failed, problem = status)
        add(modId, result.took(nanoTime() - began))
        return answer
    }

    private fun failed(modId: String, draft: TraceEntry, error: Throwable): TraceEntry {
        val denied = (error as? ModDeniedException)?.permission
            ?: return draft.copy(result = TraceProblem.resultOf(error), problem = TraceProblem.of(error))
        val outside = find(modId)?.isGranted(denied) == true
        return draft.copy(result = TraceResult.Refused, problem = if (outside) TraceProblem.OUTSIDE else null, permission = denied.id)
    }

    private fun TraceEntry.took(nanos: Long) = copy(until = now(), micros = nanos / 1_000)

    private fun TraceEntry.at(time: Long) = copy(since = time, until = time)

    /** 停用以后迟到的结果不再记，免得又占上内存 */
    private fun add(modId: String, entry: TraceEntry) {
        val log = logs[modId] ?: if (find(modId)?.running == true) logs.computeIfAbsent(modId) { Log() } else return
        put(log, entry)
    }

    private fun put(log: Log, entry: TraceEntry) = synchronized(log) {
        if (entry.reached) entry.subject?.let { host ->
            if (log.hosts.size < TraceFile.MAX_HOSTS && log.hosts.add(host)) {
                keep(log, TraceEntry(TraceKind.Host, HOST, permission = entry.permission, subject = host).at(entry.since))
            }
        }
        if (entry.lasting) keep(log, entry) else log.recent.add(entry, ids::getAndIncrement)
        changes.incrementAndGet()
    }

    private fun keep(log: Log, entry: TraceEntry) {
        log.lasting.add(entry, ids::getAndIncrement)
        log.unsaved = true
    }

    private fun permissionOf(name: String): ModPermission? = ModHook.find(name)?.permission ?: when {
        name.startsWith("menu.") -> ModPermission.Menu
        name.startsWith("source.log") -> ModPermission.Account
        name.startsWith("source.") || name.startsWith("lx.") -> ModPermission.Source
        else -> null
    }

    // ---------- 歌单叫什么 ----------

    /** 列表读过就认得；没读过的，本地歌单在改之前查一次，平台的只留编号，不为了记一笔去联网 */
    private suspend fun titleOf(modId: String, playlist: TracePlaylist): String? {
        val known = logs[modId]?.let { log -> synchronized(log) { log.titles[playlist] } }
        if (known != null || playlist.platform != null) return known
        return playlistTitle(playlist.id)?.also { remember(modId, mapOf(playlist to it)) }
    }

    private fun remember(modId: String, titles: Map<TracePlaylist, String>) {
        if (titles.isEmpty()) return
        val log = logs[modId] ?: return
        synchronized(log) {
            if (log.titles.size + titles.size > MAX_TITLES) log.titles.clear()
            titles.entries.take(MAX_TITLES).forEach { (playlist, title) -> log.titles[playlist] = title }
        }
    }

    // ---------- 写进磁盘 ----------

    /** 应用退到后台时调用。没有模组用过时什么都不做 */
    fun saveAll() {
        if (logs.isNotEmpty()) scope.launch { logs.keys.forEach { save(it) } }
    }

    /** 模组停下来了 */
    internal fun sessionEnded(modId: String) {
        if (logs[modId]?.unsaved == true) scope.launch { save(modId) }
    }

    /** 没有新内容时不碰磁盘。模组已经停用的，写完以后放掉内存 */
    internal suspend fun save(modId: String) {
        writing.withLock {
            val log = logs[modId] ?: return
            val news = synchronized(log) { if (log.unsaved) log.lasting.toList().also { log.unsaved = false } else null }
            if (news != null) try {
                withContext(Dispatchers.IO) { file.add(modId, news) }
            } catch (error: IOException) {
                NPLogger.w("ModTraces", "the trace of $modId could not be saved", error)
                log.unsaved = true
            }
            logs.computeIfPresent(modId) { _, kept -> if (kept !== log || kept.unsaved || find(modId)?.running == true) kept else null }
        }
    }

    /** 模组已经卸载，文件由调用的人删掉。正在写的时候等它写完，之后就不会再写了 */
    internal suspend fun forget(modId: String) {
        writing.withLock { logs.remove(modId) }
    }

    internal fun holds(modId: String): Boolean = logs.containsKey(modId)

    // ---------- 查看 ----------

    /** 页面打开时才要，关掉就什么都不剩 */
    fun view(modId: String) = ModTraceView(modId)

    suspend fun clear(modId: String) {
        writing.withLock {
            logs.remove(modId)
            withContext(Dispatchers.IO) { file.clear(modId) }
        }
        changes.incrementAndGet()
    }

    /** 盯着一个模组的记录，新的在前面 */
    inner class ModTraceView internal constructor(private val modId: String) {
        private var saved = TraceRecord()
        private var savedVersion = UNREAD
        private var seen = UNREAD

        /** 和上一次相比没有变化时返回空，这时只比较了两个数字 */
        suspend fun refresh(): List<TraceEntry>? {
            val stored = file.version
            val current = changes.get()
            if (stored == savedVersion && current == seen) return null
            if (stored != savedVersion) saved = withContext(Dispatchers.IO) { file.shown(modId) }
            savedVersion = stored
            seen = current
            return merged()
        }

        private fun merged(): List<TraceEntry> {
            val live = logs[modId]?.let { log -> synchronized(log) { log.recent.toList() + log.lasting.toList() } }.orEmpty()
            val ids = live.mapTo(HashSet(), TraceEntry::id)
            return (saved.entries.filterNot { it.id in ids } + TraceFile.unknownHosts(live, saved))
                .sortedWith(compareByDescending(TraceEntry::until).thenByDescending(TraceEntry::id))
        }
    }

    companion object {
        const val FETCH = "http.fetch"
        const val REDIRECT = "http.redirect"
        const val MEDIA = "media"
        const val HOST = "host"
        const val GRANTED = "app.granted"
        const val REVOKED = "app.revoked"
        const val INSTALLED = "app.installed"
        const val UPDATED = "app.updated"
        const val ENABLED = "app.enabled"
        const val DISABLED = "app.disabled"
        const val HALTED = "app.halted"
        const val SIGNED_IN = "app.signedIn"
        const val SIGNED_OUT = "app.signedOut"
        private const val MAX_RECENT = 200
        private const val MAX_LASTING = 60
        private const val MAX_TITLES = 100
        private const val MAX_NAME_CHARS = 64
        private const val UNREAD = -1
    }
}
