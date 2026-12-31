package moe.ouom.neriplayer.data.local.playlist.editing

import moe.ouom.neriplayer.data.local.media.source.mediaStoreRowKey
import moe.ouom.neriplayer.data.local.media.source.withRefreshedMediaStoreReference
import moe.ouom.neriplayer.data.model.SongItem

/** 允许同一批文件互换行号，部分重扫则不能占用未选条目的地址，否则系统歌单会把两首歌合并 */
internal fun mediaStoreReferenceUpdates(
    songs: List<SongItem>,
    scannedByPath: Map<String, SongItem>
): Map<Int, SongItem> {
    if (scannedByPath.isEmpty()) return emptyMap()
    val updates = HashMap<Int, SongItem>()
    songs.forEachIndexed { index, current ->
        val path = current.localFilePath ?: return@forEachIndexed
        val scanned = scannedByPath[path] ?: return@forEachIndexed
        val updated = withRefreshedMediaStoreReference(current, scanned) ?: return@forEachIndexed
        updates[index] = updated
    }
    if (updates.isEmpty()) return emptyMap()

    val requested = HashMap<String, Int>()
    val occupied = ArrayDeque<String>()
    songs.forEachIndexed { index, current ->
        val target = updates[index]
        if (target == null) {
            occupied.addAll(current.rowKeys())
        } else if (target.rowKeys().any { requested.put(it, index) != null }) {
            // 同一次扫描把两个路径指向同一行，等下次拿到一致的扫描结果再更新
            return emptyMap()
        }
    }
    while (occupied.isNotEmpty()) {
        val index = requested.remove(occupied.removeFirst()) ?: continue
        if (updates.remove(index) != null) occupied.addAll(songs[index].rowKeys())
    }
    return updates
}

// 旧条目可能没有路径，仍需保护原始地址，防止它在系统歌单去重时被吞掉
private fun SongItem.rowKeys() = listOfNotNull(mediaUri, mediaStoreRowKey())
