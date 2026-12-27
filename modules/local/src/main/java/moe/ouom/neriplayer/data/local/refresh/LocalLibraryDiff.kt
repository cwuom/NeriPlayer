package moe.ouom.neriplayer.data.local.refresh

import kotlin.math.abs
import moe.ouom.neriplayer.data.local.audioimport.ScannedSongSelection
import moe.ouom.neriplayer.data.local.audioimport.withMatchedLyricsOf
import moe.ouom.neriplayer.data.local.playlist.editing.ReusedMediaReferences
import moe.ouom.neriplayer.data.model.SongItem

private const val MILLIS_PER_SECOND = 1_000L

/** 文件键到修改时间（秒）的对照，修改时间未知时记为 0 */
internal typealias LocalLibraryFiles = Map<String, Long>

internal fun libraryFilesOf(songs: List<SongItem>): LocalLibraryFiles {
    val files = HashMap<String, Long>(songs.size * 2)
    songs.forEach { song ->
        // MediaStore 的修改时间只到秒，文件夹遍历给的是毫秒，统一到秒才能互相比较
        val modified = (song.sourceModifiedAtMs ?: 0L) / MILLIS_PER_SECOND
        libraryRecordKeysOf(song).forEach { key -> files.merge(key, modified, ::maxOf) }
    }
    return files
}

/** 扫描时看到的媒体库编号。[durationMs] 只在文件没变过时才有，用来认出互换了位置的两首歌 */
internal data class ScannedReference(val uri: String, val durationMs: Long = 0L)

/** 记下扫描列出的全部文件，只放行上次扫描之后新增或改动过的，其余的不再读取标签 */
internal class LocalLibraryScanObserver(
    private val baseline: LocalLibraryFiles,
    private val shared: LocalLibraryFiles = emptyMap(),
    val scanVersion: Long = 0L
) : ScannedSongSelection {
    private val observed = HashMap<String, Long>()
    private val mediaByPath = HashMap<String, ScannedReference>()

    val files: LocalLibraryFiles get() = observed
    val mediaReferences: Map<String, ScannedReference> get() = mediaByPath

    override fun select(songs: List<SongItem>): List<SongItem> {
        libraryFilesOf(songs).forEach { (key, modified) -> observed.merge(key, modified, ::maxOf) }
        return songs.filter { song ->
            val key = localLibraryFileKey(song)
            // 只认得编号、不认得路径的是移动过的文件，要放行才能更新条目
            val known = baseline[key] ?: shared[key]
            val isNews = known == null || isModified(known, observed[key])
            // 路径和时间都没变的文件也可能被媒体库重新编号
            val uri = song.mediaUri
            if (key != null && key.startsWith('/') && uri != null && uri.startsWith("content://media/")) {
                mediaByPath[key] = ScannedReference(uri, if (isNews) 0L else song.durationMs)
            }
            isNews
        }
    }
}

internal data class LocalLibraryMove(val entry: SongItem, val scanned: SongItem)

internal data class LocalLibraryDiff(
    val additions: List<SongItem>,
    val moves: List<LocalLibraryMove>,
    /** 文件在上次扫描之后改动过的歌单条目，以扫描得到的文件键索引 */
    val modified: Map<String, SongItem>,
    /** 占了搬走的歌原来位置的文件，等条目跟过去之后，下次刷新再加进来 */
    val successors: Set<String> = emptySet()
)

/**
 * 条目的媒体库编号这次归了另一个文件时，按路径给出它现在的编号。
 *
 * 编号只是失效时不改：播放会退回到文件路径，而换了引用，自定义排序和播放统计就对不上了。
 * 几个来源先后扫描，中途重新编号会让两个文件报出同一个编号，分不清归谁，留给下次刷新。
 * 时长在旧编号那边对得上、在原路径反而对不上的，是互换了位置，编号一直跟着各自的歌，按路径改会放错。
 */
internal fun reusedReferences(entries: Iterable<SongItem>, references: Map<String, ScannedReference>): ReusedMediaReferences {
    val durations = HashMap<String, Long>(references.size * 2)
    val contested = references.values.mapNotNullTo(HashSet()) { scanned ->
        scanned.uri.takeIf { durations.put(it, scanned.durationMs) != null }
    }
    val byPath = HashMap<String, String>()
    val swapped = HashSet<String>()
    entries.forEach { entry ->
        val path = entry.localFilePath ?: return@forEach
        val scanned = references[path]?.takeIf { it.uri != entry.mediaUri } ?: return@forEach
        val heldDuration = durations[entry.mediaUri] ?: return@forEach
        when {
            scanned.durationMs > 0L && !isSameLength(scanned.durationMs, entry.durationMs) &&
                isSameLength(heldDuration, entry.durationMs) -> swapped += path
            scanned.uri !in contested -> byPath[path] = scanned.uri
        }
    }
    byPath.keys.removeAll(swapped)
    return ReusedMediaReferences(byPath, durations.keys)
}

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
    if (scannedSongs.isEmpty()) return LocalLibraryDiff(emptyList(), emptyList(), emptyMap())
    val entriesByPath = HashMap<String, SongItem>(libraryEntries.size * 2)
    val entriesByContent = HashMap<String, SongItem>()
    libraryEntries.forEach { entry ->
        localLibraryFilePath(entry)?.let { entriesByPath.putIfAbsent(it, entry) }
        localLibraryContentReference(entry)?.let { entriesByContent.putIfAbsent(it, entry) }
    }
    val additions = mutableListOf<SongItem>()
    val moves = mutableListOf<LocalLibraryMove>()
    val modified = LinkedHashMap<String, SongItem>()
    val successors = HashSet<String>()
    val relocated = relocatedEntries(baseline, observed, scannedSongs, entriesByContent)
    val left = relocated.values.mapNotNullTo(HashSet(), ::localLibraryFilePath)
    // 修改时间没变的文件不会出现在 scannedSongs 里
    left.filterTo(successors) { it in observed && it !in relocated }
    scannedSongs.distinctBy(::localLibraryFileKey).forEach { song ->
        val key = localLibraryFileKey(song) ?: return@forEach
        val path = localLibraryFilePath(song)
        val known = libraryKeysOf(song).firstNotNullOfOrNull(baseline::get)
        val entryAtPath = path?.let(entriesByPath::get)
        val entryByContent = localLibraryContentReference(song)?.let(entriesByContent::get)
        when {
            key in relocated -> moves += LocalLibraryMove(entry = relocated.getValue(key), scanned = song)
            path in left -> successors += libraryKeysOf(song)
            entryAtPath != null || entryByContent.isSameFileAs(path) -> {
                val observedAt = libraryKeysOf(song).firstNotNullOfOrNull(observed::get)
                if (known != null && isModified(known, observedAt)) {
                    (entryAtPath ?: entryByContent)?.let { modified[key] = it }
                }
            }
            key in baseline -> Unit
            entryByContent != null && localLibraryFilePath(entryByContent) in observed -> additions += song
            entryByContent != null -> moves += LocalLibraryMove(entry = entryByContent, scanned = song)
            baseline.hasUnchangedContentOf(song, observed[key]) -> Unit
            else -> additions += song
        }
    }
    return LocalLibraryDiff(additions, moves, modified, successors)
}

/**
 * 旧路径已经换成别的文件时，找出带着原来的编号搬走的条目，以新位置的文件键索引。
 *
 * 编号重新分配时文件都没动，旧路径的修改时间不变；搬走的文件则把修改时间带到了新路径。
 * 顶替的文件也可能带着相同的修改时间，这时要歌名和时长都对得上才算搬走。
 */
private fun relocatedEntries(
    baseline: LocalLibraryFiles,
    observed: LocalLibraryFiles,
    scannedSongs: List<SongItem>,
    entriesByContent: Map<String, SongItem>
): Map<String, SongItem> = buildMap {
    for (song in scannedSongs) {
        val key = localLibraryFileKey(song) ?: continue
        val entry = localLibraryContentReference(song)?.let(entriesByContent::get) ?: continue
        val old = localLibraryFilePath(entry)?.takeIf { it != key } ?: continue
        val recordedAt = baseline[old]?.takeIf { it > 0L } ?: continue
        val arrived = observed[key] == recordedAt && baseline[key] != recordedAt
        if (arrived && (old !in observed || isModified(recordedAt, observed[old]) || entry.soundsLike(song))) put(key, entry)
    }
}

private fun isSameLength(firstMs: Long, secondMs: Long): Boolean =
    firstMs > 0L && secondMs > 0L && abs(firstMs - secondMs) < MILLIS_PER_SECOND

private fun SongItem.soundsLike(other: SongItem): Boolean =
    isSameLength(durationMs, other.durationMs) &&
        (originalName ?: name).equals(other.originalName ?: other.name, ignoreCase = true)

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
 * 没有勾选或已经移除的文件改名后，凭媒体库编号认出来。
 *
 * 媒体库重建后编号会重新分配，改名不会改变修改时间，两者都一致才算同一个文件，否则新歌会被漏掉。
 */
private fun LocalLibraryFiles.hasUnchangedContentOf(song: SongItem, observedAt: Long?): Boolean {
    val recordedAt = localLibraryContentReference(song)?.let(::get) ?: return false
    return recordedAt > 0L && recordedAt == observedAt
}

/** 任一方没有路径时只能靠内容地址认定是同一个文件 */
private fun SongItem?.isSameFileAs(path: String?): Boolean =
    this != null && (path == null || localLibraryFilePath(this) == null)

private fun isModified(known: Long, observed: Long?): Boolean =
    known > 0L && observed != null && observed > 0L && known != observed
