package moe.ouom.neriplayer.data.local.refresh

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import java.io.File
import moe.ouom.neriplayer.common.io.writeUtf8Atomically
import moe.ouom.neriplayer.common.logging.NPLogger

/** 用户扫描过的一个来源；[treeUri] 为空表示全盘扫描，[files] 是上次扫描见过的文件 */
internal data class LocalLibrarySource(
    val treeUri: String?,
    val files: LocalLibraryFiles
)

internal data class LocalLibraryRefreshState(
    val sources: List<LocalLibrarySource> = emptyList(),
    val volumes: Set<String> = emptySet()
) {
    fun withSource(source: LocalLibrarySource): LocalLibraryRefreshState {
        val replaced = sources.map { if (it.treeUri == source.treeUri) source else it }
        return copy(sources = if (sources.any { it.treeUri == source.treeUri }) replaced else sources + source)
    }

    fun filesOf(treeUri: String?): LocalLibraryFiles = sources.firstOrNull { it.treeUri == treeUri }?.files.orEmpty()

    /**
     * 来源之间可能重叠，任何一个来源见过的文件都不算新增，否则从一个来源移除的歌曲会被另一个来源加回来。
     * 修改时间以 [treeUri] 自己的记录为准。
     */
    fun knownFiles(treeUri: String?): LocalLibraryFiles {
        val known = HashMap<String, Long>()
        sources.filter { it.treeUri != treeUri }.forEach { known.putAll(it.files) }
        return known.apply { putAll(filesOf(treeUri)) }
    }

    /**
     * 不再扫描 [removed] 这些来源。
     *
     * 它们见过的文件要转记到剩下的来源里，否则范围更大的来源（比如全盘扫描）会把这些歌曲当成新增再加回来。
     */
    fun withoutSources(removed: Set<LocalLibrarySource>): LocalLibraryRefreshState {
        if (removed.isEmpty()) return this
        val known = HashMap<String, Long>().apply { removed.forEach { putAll(it.files) } }
        return copy(sources = (sources - removed).map { it.copy(files = known + it.files) })
    }

    fun withoutFiles(keys: Set<String>): LocalLibraryRefreshState =
        copy(sources = sources.map { it.copy(files = it.files - keys) })
}

/** 文件清单可能有数万条，逐条流式读写，也不常驻内存 */
internal class LocalLibraryRefreshStore(private val file: File) {
    fun read(): LocalLibraryRefreshState {
        if (!file.isFile) return LocalLibraryRefreshState()
        return runCatching {
            JsonReader(file.bufferedReader()).use { it.readState() }
        }.getOrElse { error ->
            NPLogger.w(TAG, "本地音乐扫描记录无法读取，等待下次手动扫描重建: ${error.message}")
            LocalLibraryRefreshState()
        }
    }

    fun write(state: LocalLibraryRefreshState) {
        file.writeUtf8Atomically { writer ->
            JsonWriter(writer).run {
                writeState(state)
                flush()
            }
        }
    }

    private fun JsonWriter.writeState(state: LocalLibraryRefreshState) {
        beginObject()
        name(KEY_VOLUMES).beginArray()
        state.volumes.forEach(::value)
        endArray()
        name(KEY_SOURCES).beginArray()
        state.sources.forEach { source ->
            beginObject()
            source.treeUri?.let { name(KEY_TREE).value(it) }
            name(KEY_FILES).beginObject()
            source.files.forEach { (key, modified) -> name(key).value(modified) }
            endObject()
            endObject()
        }
        endArray()
        endObject()
    }

    private fun JsonReader.readState(): LocalLibraryRefreshState {
        var volumes = emptySet<String>()
        var sources = emptyList<LocalLibrarySource>()
        readObject { name ->
            when (name) {
                KEY_VOLUMES -> volumes = readArray { nextString() }.toSet()
                KEY_SOURCES -> sources = readArray { readSource() }
                else -> skipValue()
            }
        }
        return LocalLibraryRefreshState(sources = sources, volumes = volumes)
    }

    private fun JsonReader.readSource(): LocalLibrarySource {
        var treeUri: String? = null
        val files = HashMap<String, Long>()
        readObject { name ->
            when (name) {
                KEY_TREE -> treeUri = nextString()
                KEY_FILES -> readObject { key -> files[key] = nextLong() }
                else -> skipValue()
            }
        }
        return LocalLibrarySource(treeUri = treeUri, files = files)
    }

    private fun JsonReader.readObject(onName: (String) -> Unit) {
        beginObject()
        while (hasNext()) onName(nextName())
        endObject()
    }

    private fun <T> JsonReader.readArray(readItem: () -> T): List<T> {
        val items = mutableListOf<T>()
        beginArray()
        while (hasNext()) items += readItem()
        endArray()
        return items
    }

    private companion object {
        const val TAG = "LocalLibraryRefresh"
        const val KEY_VOLUMES = "volumes"
        const val KEY_SOURCES = "sources"
        const val KEY_TREE = "tree"
        const val KEY_FILES = "files"
    }
}
