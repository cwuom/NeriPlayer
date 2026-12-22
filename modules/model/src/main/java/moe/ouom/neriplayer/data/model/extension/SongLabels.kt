package moe.ouom.neriplayer.data.model.extension

import moe.ouom.neriplayer.data.model.SongItem

/**
 * 模组把哪些歌显示成了什么样子
 *
 * 改过的歌名、歌手和封面只拿来显示。要存进歌单、播放历史、统计、下载或者上次的播放队列时，先用 [original] 换回原来的，
 * 模组停用以后才不会留下它改过的内容。没有模组改过时是空的，[original] 只看一眼就返回
 */
object SongLabels {
    private data class Label(val id: Long, val album: String, val name: String, val artist: String, val coverUrl: String?)

    /** 最久没用到的先忘掉。队列每次保存都会查一遍，所以队列里的歌总是最近用过的 */
    private val originals = object : LinkedHashMap<Label, Label>(INITIAL, LOAD, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Label, Label>?) = size > MAX_KNOWN
    }

    @Volatile
    private var empty = true

    /** [song] 改成 [shown] 的样子显示。[song] 可以是前一个模组改过的，记下的总是最初的样子 */
    fun remember(song: SongItem, shown: SongItem) {
        val from = label(original(song))
        val to = label(shown)
        if (from == to) return
        synchronized(originals) { originals[to] = from }
        empty = false
    }

    /** 模组改之前的样子。没有改过时返回同一个对象 */
    fun original(song: SongItem): SongItem {
        if (empty) return song
        val from = synchronized(originals) { originals[label(song)] } ?: return song
        return song.copy(
            name = from.name, artist = from.artist, coverUrl = from.coverUrl,
            // 显示着改过的歌名时编辑这首歌，记下的“原名”也是改过的那个
            originalName = if (song.originalName == song.name) from.name else song.originalName,
            originalArtist = if (song.originalArtist == song.artist) from.artist else song.originalArtist,
            originalCoverUrl = if (song.originalCoverUrl != null && song.originalCoverUrl == song.coverUrl) from.coverUrl else song.originalCoverUrl
        )
    }

    private fun label(song: SongItem) = Label(song.id, song.album, song.name, song.artist, song.coverUrl)

    private const val INITIAL = 16
    private const val LOAD = 0.75f
    private const val MAX_KNOWN = 10_000
}
