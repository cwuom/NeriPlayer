package moe.ouom.neriplayer.mod.trace

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.store.ModFile
import moe.ouom.neriplayer.mod.store.ModStore

/** [hosts] 是连接过的网站，条目被挤掉以后仍然认得出不是第一次 */
@Serializable
internal class TraceRecord(val entries: List<TraceEntry> = emptyList(), val hosts: List<String> = emptyList())

/** 关掉应用以后还留着的那一部分，和脚本、设置放在一起，卸载时一起删掉。只能在 IO 线程调用 */
internal class TraceFile(private val store: ModStore, private val installed: (modId: String) -> Boolean) {
    private val json = Json { ignoreUnknownKeys = true }
    private val changes = AtomicInteger()

    /** 写过几次，页面据此决定要不要重新读 */
    val version: Int get() = changes.get()

    @Synchronized
    fun read(modId: String): TraceRecord = try {
        json.decodeFromJsonElement<TraceRecord>(store.readObject(modId, ModFile.Trace))
    } catch (error: SerializationException) {
        NPLogger.w(TAG, "the trace of $modId is unreadable", error)
        TraceRecord()
    }

    /** 给页面看的。读不出来时只看得到这次打开以后的，不能让整个应用跟着退出 */
    fun shown(modId: String): TraceRecord = try {
        read(modId)
    } catch (error: IOException) {
        NPLogger.w(TAG, "the trace of $modId could not be read", error)
        TraceRecord()
    }

    /** 已经卸载的不再写，不然会把删掉的目录又建出来 */
    @Synchronized
    @Throws(IOException::class)
    fun add(modId: String, news: List<TraceEntry>) {
        if (!installed(modId)) return
        val old = read(modId)
        val ids = news.mapTo(HashSet(), TraceEntry::id)
        val entries = ArrayList(old.entries.filterNot { it.id in ids } + unknownHosts(news, old))
        while (entries.size > MAX_ENTRIES) entries.removeAt(TraceList.crowded(entries))
        val hosts = (old.hosts + news.filter { it.kind == TraceKind.Host }.mapNotNull(TraceEntry::subject)).distinct().takeLast(MAX_HOSTS)
        write(modId, TraceRecord(entries, hosts))
    }

    @Synchronized
    fun clear(modId: String) {
        if (installed(modId)) write(modId, TraceRecord())
    }

    private fun write(modId: String, record: TraceRecord) {
        store.writeObject(modId, ModFile.Trace, json.encodeToJsonElement(record).jsonObject)
        changes.incrementAndGet()
    }

    companion object {
        private const val TAG = "ModTraces"
        private const val MAX_ENTRIES = 100
        const val MAX_HOSTS = 100

        /** 上次打开应用时就连过的，不算第一次 */
        fun unknownHosts(news: List<TraceEntry>, saved: TraceRecord): List<TraceEntry> = news.filterNot { entry ->
            entry.kind == TraceKind.Host && entry.subject in saved.hosts && saved.entries.none { it.id == entry.id }
        }
    }
}
