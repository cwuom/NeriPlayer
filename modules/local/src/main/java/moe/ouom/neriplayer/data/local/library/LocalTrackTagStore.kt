package moe.ouom.neriplayer.data.local.library

import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import org.json.JSONArray
import org.json.JSONObject

/** 一个文件读出来的标签，加上读取时文件的修改时间；修改时间变了说明标签可能被改过 */
data class LocalTrackTagRecord(
    val tags: LocalTrackTags,
    val modifiedAtMs: Long? = null
)

/** 标签按文件引用缓存：同一个文件在几个歌单里出现也只读一次 */
fun localTrackTagKey(song: SongItem): String? =
    LocalSongSupport.identityMediaReference(song)?.takeIf { it.isNotBlank() }

/**
 * 曲目号、碟号、年份、专辑艺术家的磁盘缓存
 *
 * 这些信息只在文件标签里，读一次要打开文件；缓存丢了只是再读一遍，所以用一个普通文件保存，
 * 不放进用户数据库，也不参与备份和同步
 */
class LocalTrackTagStore(
    private val file: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val state = MutableStateFlow<Map<String, LocalTrackTagRecord>>(emptyMap())
    private val loadMutex = Mutex()
    private val writeMutex = Mutex()

    @Volatile
    private var loaded = false

    @Volatile
    private var persistedSnapshot: Map<String, LocalTrackTagRecord>? = null

    val records: StateFlow<Map<String, LocalTrackTagRecord>> = state.asStateFlow()

    fun tagsFor(song: SongItem): LocalTrackTags? = localTrackTagKey(song)?.let { state.value[it]?.tags }

    suspend fun ensureLoaded() {
        if (loaded) return
        loadMutex.withLock {
            if (loaded) return
            val stored = withContext(ioDispatcher) { readRecords(file) }
            // 加载前已经写进来的记录更新，不能被磁盘上的旧值盖掉
            state.update { current -> stored + current }
            persistedSnapshot = stored
            loaded = true
        }
    }

    fun putAll(batch: Map<String, LocalTrackTagRecord>) {
        if (batch.isEmpty()) return
        state.update { current -> current + batch }
    }

    /** 歌曲从曲库里消失后对应的记录不再有用，留着只会让文件越来越大 */
    fun retainOnly(keys: Set<String>) {
        state.update { current ->
            if (current.keys.all(keys::contains)) current else current.filterKeys(keys::contains)
        }
    }

    suspend fun persist() {
        if (!loaded) return
        writeMutex.withLock {
            val snapshot = state.value
            if (snapshot === persistedSnapshot) return
            withContext(ioDispatcher) {
                runCatching { file.writeTextAtomically(encodeRecords(snapshot)) }
                    .onSuccess { persistedSnapshot = snapshot }
                    .onFailure { NPLogger.w(TAG, "persist track tags failed: ${it.message}") }
            }
        }
    }

    private companion object {
        const val TAG = "LocalTrackTagStore"
    }
}

private const val FORMAT_VERSION = 1
private const val KEY_VERSION = "v"
private const val KEY_ENTRIES = "e"

internal fun encodeRecords(records: Map<String, LocalTrackTagRecord>): String {
    val entries = JSONObject()
    records.forEach { (key, record) ->
        val tags = record.tags
        entries.put(
            key,
            JSONArray()
                .put(tags.trackNumber ?: JSONObject.NULL)
                .put(tags.discNumber ?: JSONObject.NULL)
                .put(tags.year ?: JSONObject.NULL)
                .put(tags.albumArtist ?: JSONObject.NULL)
                .put(tags.directory ?: JSONObject.NULL)
                .put(record.modifiedAtMs ?: JSONObject.NULL)
                .put(tags.albumMissing)
        )
    }
    return JSONObject().put(KEY_VERSION, FORMAT_VERSION).put(KEY_ENTRIES, entries).toString()
}

internal fun decodeRecords(raw: String): Map<String, LocalTrackTagRecord> {
    val root = JSONObject(raw)
    // 格式变了就整份丢弃重读，比猜旧字段的含义安全
    if (root.optInt(KEY_VERSION) != FORMAT_VERSION) return emptyMap()
    val entries = root.optJSONObject(KEY_ENTRIES) ?: return emptyMap()
    val result = HashMap<String, LocalTrackTagRecord>(entries.length())
    entries.keys().forEach { key ->
        val values = entries.optJSONArray(key) ?: return@forEach
        result[key] = LocalTrackTagRecord(
            tags = LocalTrackTags(
                trackNumber = values.intOrNull(0),
                discNumber = values.intOrNull(1),
                year = values.intOrNull(2),
                albumArtist = values.stringOrNull(3),
                directory = values.stringOrNull(4),
                albumMissing = values.optBoolean(6, false)
            ),
            modifiedAtMs = if (values.isNull(5)) null else values.optLong(5).takeIf { it > 0L }
        )
    }
    return result
}

private fun readRecords(file: File): Map<String, LocalTrackTagRecord> {
    if (!file.isFile) return emptyMap()
    return runCatching { decodeRecords(file.readText()) }
        .onFailure { NPLogger.w("LocalTrackTagStore", "read track tags failed: ${it.message}") }
        .getOrDefault(emptyMap())
}

private fun JSONArray.intOrNull(index: Int): Int? =
    if (index >= length() || isNull(index)) null else optInt(index).takeIf { it > 0 }

private fun JSONArray.stringOrNull(index: Int): String? =
    if (index >= length() || isNull(index)) null else optString(index).takeIf { it.isNotBlank() }
