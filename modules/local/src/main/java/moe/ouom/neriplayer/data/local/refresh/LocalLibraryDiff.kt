package moe.ouom.neriplayer.data.local.refresh

import kotlin.math.abs
import moe.ouom.neriplayer.data.local.audioimport.ScannedSongSelection
import moe.ouom.neriplayer.data.local.audioimport.withMatchedLyricsOf
import moe.ouom.neriplayer.data.local.media.source.mediaStoreRowKey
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

/** 记下扫描列出的全部文件，只放行上次扫描之后新增或改动过的，其余的不再读取标签 */
internal class LocalLibraryScanObserver(
    private val baseline: LocalLibraryFiles,
    private val shared: LocalLibraryFiles = emptyMap()
) : ScannedSongSelection {
    private val observed = HashMap<String, Long>()

    val files: LocalLibraryFiles get() = observed

    override fun select(songs: List<SongItem>): List<SongItem> {
        libraryFilesOf(songs).forEach { (key, modified) -> observed.merge(key, modified, ::maxOf) }
        return songs.filter { song ->
            // 只认得编号、不认得路径的是移动过的文件，要放行才能更新条目
            val key = localLibraryFileKey(song)
            val known = baseline[key] ?: shared[key] ?: return@filter true
            isModified(known, observed[key])
        }
    }
}

internal data class LocalLibraryMove(val entry: SongItem, val scanned: SongItem)

internal data class LocalLibraryDiff(
    val additions: List<SongItem>,
    val moves: List<LocalLibraryMove>,
    /** 文件在上次扫描之后改动过的歌单条目，以扫描得到的文件键索引 */
    val modified: Map<String, SongItem>,
    val deferred: Set<String> = emptySet()
)

// 清理中断可能只写完了扫描清单，两个旧键在所有来源中都消失才允许全盘扫描复核被占用的编号
internal fun LocalLibrarySource.canRecheckRow(path: String, reference: String, known: LocalLibraryFiles): Boolean =
    path in files || (treeUri == null && path !in known && reference !in known)

/** 旧位置还在或扫描不完整时，先不记录新位置，下次才能重新判断是不是移动 */
internal fun LocalLibraryDiff.confirmMoves(
    source: LocalLibrarySource,
    probe: LocalLibraryFileProbe,
    complete: Boolean,
    known: LocalLibraryFiles = source.files
): LocalLibraryDiff {
    if (moves.isEmpty()) return this
    val (confirmed, uncertain) = moves.partition { move ->
        val path = localLibraryFilePath(move.entry) ?: return@partition false
        if (!complete) return@partition false
        val reference = move.entry.mediaUri
        val modified = source.files[path]
        if (reference != null && source.canRecheckRow(path, reference, known) && move.isDifferentRecording(modified)) {
            // 不继承原歌曲的编辑，仍由清理流程两次确认旧文件缺失后再释放编号
            val verified = source.treeUri == null && probe.canReadContent(reference)
            probe.noteReassignedRow(path, reference, confirmed = verified)
            return@partition false
        }
        // 只有歌单保留的时间不能证明改名，避免把用户编辑转给新文件
        modified != null && probe.confirmsMissingPath(path)
    }
    if (uncertain.isEmpty()) return this
    return copy(moves = confirmed, deferred = deferred + uncertain.flatMap { libraryKeysOf(it.scanned) })
}

private fun LocalLibraryMove.isDifferentRecording(modified: Long?): Boolean {
    val row = entry.mediaStoreRowKey() ?: return false
    if (row != scanned.mediaStoreRowKey()) return true
    val oldKey = entry.sourceStableKey
    val newKey = scanned.sourceStableKey
    if (!oldKey.isNullOrBlank() && !newKey.isNullOrBlank()) return oldKey != newKey
    val previous = modified ?: entry.sourceModifiedAtMs?.div(MILLIS_PER_SECOND) ?: return false
    // 不同读取器对时长取整的方式可能不同，普通改名和小幅误差仍沿用原条目
    return entry.durationMs > 0 && scanned.durationMs > 0 &&
        abs(entry.durationMs - scanned.durationMs) >= MILLIS_PER_SECOND &&
        isModified(previous, scanned.sourceModifiedAtMs?.div(MILLIS_PER_SECOND))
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
    val deferred = HashSet<String>()
    scannedSongs.distinctBy(::localLibraryFileKey).forEach { song ->
        val key = localLibraryFileKey(song) ?: return@forEach
        val path = localLibraryFilePath(song)
        val known = libraryKeysOf(song).firstNotNullOfOrNull(baseline::get)
        val entryAtPath = path?.let(entriesByPath::get)
        val entryByContent = localLibraryContentReference(song)?.let(entriesByContent::get)
        when {
            // 已经换号但新地址还打不开，不能拿旧编号读另一首歌的标签
            entryAtPath?.hasNewMediaStoreRow(song) == true -> deferred += libraryKeysOf(song)
            entryAtPath != null || entryByContent.isSameFileAs(path) -> {
                val observedAt = libraryKeysOf(song).firstNotNullOfOrNull(observed::get)
                if (known != null && isModified(known, observedAt)) {
                    (entryAtPath ?: entryByContent)?.let { modified[key] = it }
                }
            }
            key in baseline -> Unit
            // 原路径仍在，另一个文件复用了它的旧编号。等原条目换号成功后再处理新文件
            entryByContent != null && localLibraryFilePath(entryByContent) in observed ->
                deferred += libraryKeysOf(song)
            entryByContent != null -> moves += LocalLibraryMove(entry = entryByContent, scanned = song)
            baseline.hasUnchangedContentOf(song, observed[key]) -> Unit
            else -> additions += song
        }
    }
    return LocalLibraryDiff(additions, moves, modified, deferred)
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
