package moe.ouom.neriplayer.data.local.refresh

import moe.ouom.neriplayer.data.local.audioimport.ScannedSongSelection
import moe.ouom.neriplayer.data.local.audioimport.withMatchedLyricsOf
import moe.ouom.neriplayer.data.model.SongItem

private const val MILLIS_PER_SECOND = 1_000L

/** 文件键到修改时间（秒）的对照，修改时间未知时记为 0 */
internal typealias LocalLibraryFiles = Map<String, Long>

internal fun libraryFilesOf(songs: List<SongItem>): LocalLibraryFiles {
    val files = HashMap<String, Long>(songs.size * 2)
    songs.forEach { song ->
        // MediaStore 的修改时间只到秒，文件夹遍历给的是毫秒，统一到秒才能互相比较
        val modified = (song.sourceModifiedAtMs ?: 0L) / MILLIS_PER_SECOND
        localLibraryFileKey(song)?.let { key -> files.merge(key, modified, ::maxOf) }
    }
    return files
}

/** 记下扫描列出的全部文件，只放行上次扫描之后新增或改动过的，其余的不再读取标签 */
internal class LocalLibraryScanObserver(private val baseline: LocalLibraryFiles) : ScannedSongSelection {
    private val observed = HashMap<String, Long>()

    val files: LocalLibraryFiles get() = observed

    override fun select(songs: List<SongItem>): List<SongItem> {
        libraryFilesOf(songs).forEach { (key, modified) -> observed.merge(key, modified, ::maxOf) }
        return songs.filter { song ->
            val known = song.libraryKeys().firstNotNullOfOrNull(baseline::get) ?: return@filter true
            isModified(known, observed[localLibraryFileKey(song)])
        }
    }
}

internal data class LocalLibraryMove(val entry: SongItem, val scanned: SongItem)

internal data class LocalLibraryDiff(
    val additions: List<SongItem>,
    val moves: List<LocalLibraryMove>,
    /** 歌单里的条目，文件在上次扫描之后改动过 */
    val modified: List<SongItem>
)

/**
 * 对照上次扫描的 [baseline] 找出需要写回歌单的变化。
 *
 * 上次就扫描到但不在歌单里的文件，是用户没有勾选或已经移除的，不能再加回来。
 */
internal fun diffLocalLibrary(
    baseline: LocalLibraryFiles,
    observed: LocalLibraryFiles,
    scannedSongs: List<SongItem>,
    libraryEntries: List<SongItem>
): LocalLibraryDiff {
    val entriesByPath = HashMap<String, SongItem>(libraryEntries.size * 2)
    val entriesByContent = HashMap<String, SongItem>()
    libraryEntries.forEach { entry ->
        localLibraryFilePath(entry)?.let { entriesByPath.putIfAbsent(it, entry) }
        localLibraryContentReference(entry)?.let { entriesByContent.putIfAbsent(it, entry) }
    }
    val additions = mutableListOf<SongItem>()
    val moves = mutableListOf<LocalLibraryMove>()
    val modified = mutableListOf<SongItem>()
    scannedSongs.distinctBy(::localLibraryFileKey).forEach { song ->
        val path = localLibraryFilePath(song)
        val known = song.libraryKeys().firstNotNullOfOrNull(baseline::get)
        val entryAtPath = path?.let(entriesByPath::get)
        val entryByContent = localLibraryContentReference(song)?.let(entriesByContent::get)
        when {
            entryAtPath != null || entryByContent.isSameFileAs(path) -> {
                val observedAt = song.libraryKeys().firstNotNullOfOrNull(observed::get)
                if (known != null && isModified(known, observedAt)) {
                    (entryAtPath ?: entryByContent)?.let(modified::add)
                }
            }
            known != null -> Unit
            entryByContent != null -> moves += LocalLibraryMove(entry = entryByContent, scanned = song)
            localLibraryFileKey(song) != null -> additions += song
        }
    }
    return LocalLibraryDiff(additions, moves, modified)
}

/** 移动或改名后沿用条目上的自定义信息，扫描结果只带文件自身的标签 */
internal fun LocalLibraryMove.scannedWithUserEdits(): SongItem {
    val edited = scanned.copy(
        customName = entry.customName,
        customArtist = entry.customArtist,
        customCoverUrl = entry.customCoverUrl,
        userLyricOffsetMs = entry.userLyricOffsetMs
    )
    return edited.withMatchedLyricsOf(entry)
}

/**
 * 下一次对照用的基线。没列出来的旧文件只有确认不存在才忘掉：
 * 存储卡暂时拔出时忘掉，重新插入后用户移除过的歌曲会被当成新增。
 */
internal fun nextLibraryFiles(
    baseline: LocalLibraryFiles,
    observed: LocalLibraryFiles,
    isMissing: (path: String) -> Boolean
): LocalLibraryFiles =
    baseline.filterKeys { key -> key !in observed && !(isLibraryPathKey(key) && isMissing(key)) } + observed

private fun SongItem.libraryKeys(): List<String> =
    listOfNotNull(localLibraryFilePath(this), localLibraryContentReference(this))

/** 任一方没有路径时只能靠内容地址认定是同一个文件 */
private fun SongItem?.isSameFileAs(path: String?): Boolean =
    this != null && (path == null || localLibraryFilePath(this) == null)

private fun isModified(known: Long, observed: Long?): Boolean =
    known > 0L && observed != null && observed > 0L && known != observed
