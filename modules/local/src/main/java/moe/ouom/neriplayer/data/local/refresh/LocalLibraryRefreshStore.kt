package moe.ouom.neriplayer.data.local.refresh

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import java.io.File
import moe.ouom.neriplayer.common.io.writeUtf8Atomically
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.library.isDirectoryInside
import moe.ouom.neriplayer.data.local.library.localSongDirectory
import moe.ouom.neriplayer.data.local.library.localTreeDirectory
import moe.ouom.neriplayer.data.model.SongItem

/** 用户扫描过的一个来源；[treeUri] 为空表示全盘扫描，[files] 是上次扫描见过的文件 */
internal data class LocalLibrarySource(
    val treeUri: String?,
    val files: LocalLibraryFiles
) {
    val directory: String? get() = directoryOf(treeUri)
}

/** 全盘扫描不属于任何文件夹，云盘之类的授权也对不上真实目录，这两种都返回空 */
private fun directoryOf(treeUri: String?): String? = treeUri?.let { localTreeDirectory(it) }

internal data class LocalLibraryRefreshState(
    val sources: List<LocalLibrarySource> = emptyList(),
    val volumes: Set<String> = emptySet(),
    /** 用户移除过的文件夹，范围更大的来源在里面扫到新文件也不加回来 */
    val removedFolders: Set<String> = emptySet()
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

    fun withRemovedFolder(directory: String): LocalLibraryRefreshState =
        copy(removedFolders = removedFolders.filterNotTo(LinkedHashSet()) { isDirectoryInside(it, directory) } + directory)

    /**
     * 去掉移除过的文件夹里的 [songs]
     *
     * 移除之后又单独添加过里面的文件夹时，以后来添加的为准。不管是哪个来源先扫到的都一样：
     * 见过的文件不再算新增，全盘扫描先看到却不要的话，那个文件夹自己再扫就不会加了
     */
    fun withoutRemovedFolders(songs: List<SongItem>): List<SongItem> {
        if (removedFolders.isEmpty()) return songs
        val granted = sources.mapNotNull { it.directory }
        return songs.filterNot { song ->
            val directory = localSongDirectory(song) ?: return@filterNot false
            removedFolders.any { removed ->
                isDirectoryInside(directory, removed) &&
                    granted.none { isDirectoryInside(it, removed) && isDirectoryInside(directory, it) }
            }
        }
    }

    /** 用户从一次扫描里又选了 [songs]，它们所在的文件夹恢复自动扫描 */
    fun withFoldersAddedBack(songs: List<SongItem>, treeUri: String?): LocalLibraryRefreshState {
        if (removedFolders.isEmpty()) return this
        val directories = songs.mapNotNullTo(HashSet()) { localSongDirectory(it) }
        val scanned = directoryOf(treeUri)
        return copy(removedFolders = removedFolders.filterNotTo(LinkedHashSet()) { removed ->
            // 只添加了里面的一个子文件夹，其余部分仍然不要
            val onlySubfolder = scanned != null && scanned != removed && isDirectoryInside(scanned, removed)
            !onlySubfolder && directories.any { isDirectoryInside(it, removed) }
        })
    }

    fun withoutFiles(keys: Set<String>): LocalLibraryRefreshState =
        if (keys.isEmpty()) this else copy(sources = sources.map { it.copy(files = it.files - keys) })
}

/** 只在一轮刷新内复用，读取版本和替换快照都在扫描记录锁内 */
internal class LocalLibraryRefreshSnapshot(private val store: LocalLibraryRefreshStore) {
    private var version = -1L
    private lateinit var state: LocalLibraryRefreshState
    private var shared: LocalLibraryFiles? = null
    val pendingReferences = HashMap<String, ScannedReference>()

    fun read(): LocalLibraryRefreshState {
        if (version != store.version) {
            // 手动导入或移除后，早先观察到的编号也可能已经过期
            pendingReferences.clear()
            replace(store.read())
        }
        return state
    }

    fun write(updated: LocalLibraryRefreshState) {
        store.write(updated)
        replace(updated)
    }

    private fun replace(updated: LocalLibraryRefreshState) {
        state = updated
        version = store.version
        shared = null
    }

    fun observer(treeUri: String?): LocalLibraryScanObserver {
        val state = read()
        val all = shared ?: HashMap<String, Long>().apply {
            state.sources.forEach { putAll(it.files) }
        }.also { shared = it }
        return LocalLibraryScanObserver(state.filesOf(treeUri), all, version)
    }
}

/** 文件清单可能有数万条，逐条流式读写，也不常驻内存 */
internal class LocalLibraryRefreshStore(private val file: File) {
    var version = 0L
        private set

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
        // 写入抛错也重新确认磁盘状态
        version++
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
        name(KEY_REMOVED_FOLDERS).beginArray()
        state.removedFolders.forEach(::value)
        endArray()
        endObject()
    }

    private fun JsonReader.readState(): LocalLibraryRefreshState {
        var volumes = emptySet<String>()
        var sources = emptyList<LocalLibrarySource>()
        var removedFolders = emptySet<String>()
        readObject { name ->
            when (name) {
                KEY_VOLUMES -> volumes = readArray { nextString() }.toSet()
                KEY_SOURCES -> sources = readArray { readSource() }
                KEY_REMOVED_FOLDERS -> removedFolders = readArray { nextString() }.toSet()
                else -> skipValue()
            }
        }
        return LocalLibraryRefreshState(sources, volumes, removedFolders)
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
        const val KEY_REMOVED_FOLDERS = "removedFolders"
        const val KEY_TREE = "tree"
        const val KEY_FILES = "files"
    }
}
