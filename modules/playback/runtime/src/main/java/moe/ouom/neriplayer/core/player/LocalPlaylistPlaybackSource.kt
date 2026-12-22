package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem

internal class LocalPlaylistPlaybackSource(
    val playlistId: Long,
    songs: List<SongItem>
) {
    // 只保留点歌时的引用快照，调用方随后编辑歌单不会改变本次播放归属
    private var originals = songs.toTypedArray()
    private var indexedKeys: Set<String>? = null

    @Synchronized
    fun contains(song: SongItem?): Boolean {
        if (song == null) return false
        indexedKeys?.let { return song.stableKey() in it }
        if (originals.any { it === song }) return true

        // 补充标签后对象可能已替换，同 id 的候选仍须校验完整身份
        val key = song.stableKey()
        if (originals.any { it.id == song.id && it.stableKey() == key }) return true

        // 插歌或本地副本的 id 发生迁移时才建立完整索引，同时释放原曲目引用
        val keys = originals.mapTo(HashSet(originals.size)) { it.stableKey() }
        indexedKeys = keys
        originals = emptyArray()
        return key in keys
    }
}
