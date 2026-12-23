package moe.ouom.neriplayer.data.model.extension

import moe.ouom.neriplayer.data.model.SongItem

/**
 * 模组把哪些歌显示成了什么样子
 *
 * 改过的歌名、歌手和封面只拿来显示。要存进歌单、播放历史、统计、下载或者上次的播放队列时，先用 [original] 换回原来的，
 * 模组停用以后才不会留下它改过的内容。没有模组改过时是空的，[original] 只看一眼就返回
 *
 * 认的是这首歌显示成的样子，不是哪个对象。平台恰好在应用开着时自己把歌名改得和模组一样，那次打开期间存下的仍是改名之前的
 */
object SongLabels : SongLabelBook(ROOM)

/** 几万首，每首几百字节。一次打开应用很难看这么多首被改过的歌 */
private const val ROOM = 30_000

/** 最多记 [room] 种样子。记下的不会忘，改过的歌可能还开在哪个列表里，忘了就换不回去 */
open class SongLabelBook(private val room: Int) {
    private data class Label(val id: Long, val album: String, val name: String, val artist: String, val coverUrl: String?)

    private val originals = HashMap<Label, Label>()

    @Volatile
    private var empty = true

    /**
     * [song] 改成 [shown] 的样子显示。[song] 可以是前一个模组改过的，记下的总是最初的样子
     *
     * 返回可以显示的那个。记满以后新的样子不再收，返回 [song] 自己，宁可少改几首也不能把改过的存下去
     */
    fun remember(song: SongItem, shown: SongItem): SongItem {
        val from = label(original(song))
        val to = label(shown)
        if (from == to) return shown
        synchronized(originals) {
            if (originals.size >= room && to !in originals) return song
            originals[to] = from
        }
        empty = false
        return shown
    }

    /** 模组改之前的样子。没有改过时返回同一个对象 */
    fun original(song: SongItem): SongItem {
        val from = known(song) ?: return song
        return song.copy(
            name = from.name, artist = from.artist, coverUrl = from.coverUrl,
            // 显示着改过的歌名时编辑这首歌，记下的“原名”也是改过的那个
            originalName = if (song.originalName == song.name) from.name else song.originalName,
            originalArtist = if (song.originalArtist == song.artist) from.artist else song.originalArtist,
            originalCoverUrl = if (song.originalCoverUrl != null && song.originalCoverUrl == song.coverUrl) from.coverUrl else song.originalCoverUrl
        )
    }

    /**
     * 用户在显示着 [shown] 时编辑这首歌，得到 [edited]
     *
     * 只改了其中一样时，剩下的仍是模组改的样子，也要能换回去；用户改的那一样留着
     */
    fun edited(shown: SongItem, edited: SongItem): SongItem {
        val from = known(shown) ?: return edited
        fun <T> putBack(now: T, changed: T, first: T) = if (now == changed) first else now
        val kept = edited.copy(
            originalName = if (edited.name == shown.name) edited.originalName else putBack(edited.originalName, shown.name, from.name),
            originalArtist = if (edited.artist == shown.artist) edited.originalArtist else putBack(edited.originalArtist, shown.artist, from.artist)
        )
        val plain = kept.copy(
            name = putBack(kept.name, shown.name, from.name), artist = putBack(kept.artist, shown.artist, from.artist),
            coverUrl = putBack(kept.coverUrl, shown.coverUrl, from.coverUrl)
        )
        return remember(plain, kept)
    }

    private fun known(song: SongItem): Label? = if (empty) null else synchronized(originals) { originals[label(song)] }

    private fun label(song: SongItem) = Label(song.id, song.album, song.name, song.artist, song.coverUrl)
}
