package moe.ouom.neriplayer.data.local.refresh

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.data.local.media.source.mediaStoreRowKey
import moe.ouom.neriplayer.data.local.media.source.scannedMediaStoreFilesByPath
import moe.ouom.neriplayer.data.local.media.source.withRefreshedMediaStoreReference
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem

/** 新行有冲突时也要延后读标签，不能再拿旧编号打开文件 */
internal fun SongItem.hasNewMediaStoreRow(scanned: SongItem): Boolean {
    if (mediaUri == scanned.mediaUri) return false
    val previous = mediaStoreRowKey() ?: return false
    val replacement = scanned.mediaStoreRowKey() ?: return false
    return previous != replacement
}

/** 行号变化不改变文件时间，按歌单当前地址检查，不能只对照上次的扫描记录 */
internal class LocalLibraryMediaStoreRefresh(
    private val repository: LocalPlaylistRepository,
    private val storage: LocalLibraryStorage
) {
    private var indexed: List<SongItem>? = null
    private var byPath: Map<String, SongItem> = emptyMap()

    private fun currentFiles(): Map<String, SongItem> {
        val songs = LocalFilesPlaylist.firstOrNull(repository.playlists.value)?.songs.orEmpty()
        if (songs !== indexed) {
            byPath = scannedMediaStoreFilesByPath(songs)
            indexed = songs
        }
        return byPath
    }

    fun candidates(songs: List<SongItem>): Map<String, SongItem> {
        val scanned = scannedMediaStoreFilesByPath(songs)
        if (scanned.isEmpty()) return emptyMap()
        val current = currentFiles()
        return scanned.filter { (path, song) ->
            val entry = current[path] ?: return@filter false
            entry.hasNewMediaStoreRow(song) && withRefreshedMediaStoreReference(entry, song) != null
        }
    }

    /** 整个媒体库换号时可能要打开几千个文件，扫描成功后再检查，允许中途取消 */
    suspend fun readable(candidates: Map<String, SongItem>): Map<String, SongItem> {
        if (candidates.isEmpty()) return emptyMap()
        val context = currentCoroutineContext()
        return candidates.filterValues { song ->
            context.ensureActive()
            val reference = song.mediaUri ?: return@filterValues false
            storage.openContent(reference) == LocalLibraryFileState.PRESENT
        }
    }

    /** 仅释放已有文件换号后被新路径占用的编号，用户没选的路径仍留在清单里 */
    fun reusedReferences(
        replacements: Map<String, SongItem>,
        scanned: List<SongItem>,
        known: LocalLibraryFiles
    ): Set<String> {
        if (scanned.isEmpty()) return emptySet()
        val current = currentFiles()
        val previous = replacements.keys.mapNotNullTo(HashSet()) { path -> current[path]?.mediaUri }
        return scanned.mapNotNullTo(HashSet()) { song ->
            val reference = song.mediaUri ?: return@mapNotNullTo null
            if (reference !in previous || reference !in known) return@mapNotNullTo null
            val path = localLibraryFilePath(song) ?: return@mapNotNullTo null
            reference.takeIf { path !in known && path !in current }
        }
    }

    /** 只有完整的全盘扫描确认另一个已知路径占用旧编号，才能复核旧文件是否消失 */
    fun noteBlockedRows(
        source: LocalLibrarySource,
        known: LocalLibraryFiles,
        replacements: Map<String, SongItem>,
        repaired: Map<String, String>,
        probe: LocalLibraryFileProbe
    ) {
        if (source.treeUri != null) return
        val occupied = HashSet<String>()
        for ((path, song) in replacements) {
            if (path in repaired || path !in source.files) continue
            if (!occupied.add(song.mediaStoreRowKey() ?: continue)) return
        }
        if (occupied.isEmpty()) return
        for ((path, entry) in currentFiles()) {
            val reference = entry.mediaUri ?: continue
            if (entry.mediaStoreRowKey() in occupied && source.canRecheckRow(path, reference, known)) {
                probe.noteReassignedRow(path, reference)
            }
        }
    }

    /** 返回实际更新的路径和它原来的地址，别让旧编号挡住同一批里的新文件 */
    suspend fun apply(replacements: Map<String, SongItem>): Map<String, String> {
        val previous = currentFiles()
        if (repository.refreshMediaStoreReferences(replacements) == 0) return emptyMap()
        val current = currentFiles()
        return buildMap {
            replacements.forEach { (path, song) ->
                val old = previous[path]?.mediaUri ?: return@forEach
                if (current[path]?.mediaUri == song.mediaUri && old != song.mediaUri) put(path, old)
            }
        }
    }
}
