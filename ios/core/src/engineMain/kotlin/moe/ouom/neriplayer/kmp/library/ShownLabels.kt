package moe.ouom.neriplayer.kmp.library

import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.Volatile
import moe.ouom.neriplayer.kmp.model.Song

/**
 * 模组把哪些歌显示成了什么样子，和安卓的 SongLabels 一个用法。
 *
 * 改过的歌名、歌手和封面只拿来显示。存进歌单、历史、统计、下载或上次的队列之前先用 [original] 换回原来的，
 * 模组停用以后才不会留下它改过的内容。认的是显示成的样子，不是哪个对象
 */
internal object ShownLabels {
    private data class Label(val key: String, val title: String, val artist: String, val coverUrl: String?)

    private val originals = ConcurrentHashMap<Label, Label>()

    @Volatile
    private var isEmpty = true

    /** [song] 改成 [shown] 的样子显示，返回可以显示的那个。记满以后新的样子不再收，宁可少改几首也不能把改过的存下去 */
    fun remember(song: Song, shown: Song): Song {
        val from = label(original(song))
        val to = label(shown)
        if (from == to) return shown
        if (originals.size >= ROOM && !originals.containsKey(to)) return song
        originals[to] = from
        isEmpty = false
        return shown
    }

    /** 模组改之前的样子，没有改过时就是它自己 */
    fun original(song: Song): Song {
        if (isEmpty) return song
        val from = originals[label(song)] ?: return song
        return song.copy(title = from.title, artist = from.artist, coverUrl = from.coverUrl)
    }

    /** 用户在显示着 [shown] 时编辑这首歌：没动过的那几样仍是模组写的，不算用户改的 */
    fun untouched(shown: Song, edit: SongEdit): SongEdit {
        if (original(shown) === shown) return edit
        return edit.copy(
            title = edit.title?.takeIf { it != shown.title }, artist = edit.artist?.takeIf { it != shown.artist },
            coverUrl = edit.coverUrl?.takeIf { it != shown.coverUrl }
        )
    }

    /** [shown] 的改动存成 [saved] 以后显示什么。没动过的那几样仍是模组改的样子，也还能换回去 */
    fun edited(shown: Song, saved: Song): Song {
        val from = original(shown)
        if (from === shown) return saved
        return remember(saved, saved.copy(
            title = if (saved.title == from.title) shown.title else saved.title,
            artist = if (saved.artist == from.artist) shown.artist else saved.artist,
            coverUrl = if (saved.coverUrl == from.coverUrl) shown.coverUrl else saved.coverUrl
        ))
    }

    private fun label(song: Song) = Label(song.key, song.title, song.artist, song.coverUrl)

    /** 几万首，每首几百字节。一次打开应用很难看这么多首被改过的歌 */
    private const val ROOM = 30_000
}
