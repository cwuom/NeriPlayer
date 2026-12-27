package moe.ouom.neriplayer.data.local.playlist.editing

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/**
 * 媒体库把编号换给别的文件之后，各个路径现在的编号
 *
 * [byPath] 是路径现在的编号，[inUse] 是这次扫描见到的全部编号
 */
internal class ReusedMediaReferences(val byPath: Map<String, String>, private val inUse: Set<String>) {
    /** 旧编号已经归了别的文件时给出新编号；同一个路径可以记着几个旧编号，只是失效的那些不改 */
    fun replacementFor(song: SongItem): String? {
        val current = byPath[song.localFilePath] ?: return null
        val old = song.mediaUri
        return current.takeIf { it != old && old in inUse }
    }
}

/** 新编号还记在别的条目上时先不改：同一个引用的两条会被当成同一首歌合并 */
internal fun withoutTakenReferences(reused: ReusedMediaReferences, playlists: List<LocalPlaylist>): Map<String, String> {
    val changes = HashMap(reused.byPath)
    val pathByTarget = changes.entries.associate { (path, reference) -> reference to path }
    val held = HashMap<String, MutableSet<String>>()
    val taken = ArrayDeque<String>()
    playlists.forEach { playlist ->
        playlist.songs.forEach { song ->
            val reference = song.mediaUri ?: return@forEach
            val path = song.localFilePath
            when {
                path != null && reused.replacementFor(song) != null -> held.getOrPut(path, ::HashSet).add(reference)
                // 同一个文件的另一条已经用上新编号，不算被别人占着
                reference != reused.byPath[path] -> taken.add(reference)
            }
        }
    }
    // 一条不能改，它手里的编号就空不出来，等着这个编号的那条也不能改
    while (taken.isNotEmpty()) {
        val path = pathByTarget[taken.removeFirst()] ?: continue
        if (changes.remove(path) != null) held[path]?.let(taken::addAll)
    }
    return changes
}
