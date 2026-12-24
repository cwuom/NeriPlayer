package moe.ouom.neriplayer.kmp.library

import moe.ouom.neriplayer.common.search.pinyinSortText
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import moe.ouom.neriplayer.kmp.model.Song

/** 排序要用、但不在歌曲信息里的东西 */
internal class SongFacts(val joinedAt: Long = 0, val playCount: Long = 0, val heardMs: Long = 0, val lastPlayedAt: Long = 0)

/**
 * 按 [order] 排出显示顺序，规则和安卓一致：取值相同的保持歌单原来的先后；
 * 没写歌手、不知道时长这类缺失的，正序倒序都排在末尾
 */
internal fun sortSongs(songs: List<Song>, order: LocalPlaylistSortOrder, facts: Map<String, SongFacts>): List<Song> {
    if (order.field == LocalPlaylistSortField.CUSTOM) return if (order.descending) songs.asReversed().toList() else songs
    if (songs.size < 2) return songs
    val keyed = songs.map { it to sortKey(it, order.field, facts[it.key] ?: SongFacts()) }
    return keyed.sortedWith { (_, left), (_, right) ->
        when {
            left.isMissing != right.isMissing -> if (left.isMissing) 1 else -1
            order.descending -> right.compareTo(left)
            else -> left.compareTo(right)
        }
    }.map { it.first }
}

private class SortKey(val text: String = "", val original: String = "", val number: Long = 0, val isMissing: Boolean = false, val isFileName: Boolean = false) :
    Comparable<SortKey> {
    override fun compareTo(other: SortKey): Int {
        val byText = if (isFileName) compareNaturally(text, other.text) else compareValuesBy(this, other, { it.text }, { it.original })
        return if (byText != 0) byText else number.compareTo(other.number)
    }
}

private fun sortKey(song: Song, field: LocalPlaylistSortField, facts: SongFacts): SortKey = when (field) {
    LocalPlaylistSortField.CUSTOM -> SortKey()
    LocalPlaylistSortField.TITLE -> textKey(song.title)
    LocalPlaylistSortField.ARTIST -> textKey(song.artist)
    LocalPlaylistSortField.ALBUM -> textKey(song.album)
    LocalPlaylistSortField.TRACK_NUMBER -> textKey(song.album, number = song.albumPosition.toLong())
    LocalPlaylistSortField.FILE_NAME -> SortKey(text = song.relativePath?.substringAfterLast('/') ?: song.title, isFileName = true)
    LocalPlaylistSortField.DURATION -> numberKey(song.durationMs)
    LocalPlaylistSortField.DATE_ADDED -> numberKey(facts.joinedAt)
    // 没播放过的按 0 排：升序时在最前，正好用来找冷门歌
    LocalPlaylistSortField.PLAY_COUNT -> SortKey(number = facts.playCount)
    LocalPlaylistSortField.LISTEN_TIME -> SortKey(number = facts.heardMs)
    LocalPlaylistSortField.LAST_PLAYED -> SortKey(number = facts.lastPlayedAt)
}

private fun numberKey(value: Long) = SortKey(number = value, isMissing = value <= 0)

/** 汉字换成拼音，中英文歌名才能按同一套 A–Z 穿插 */
private fun textKey(value: String, number: Long = 0): SortKey {
    val text = value.trim()
    return SortKey(pinyinSortText(text).lowercase(), text, number, isMissing = text.isEmpty())
}

/** 数字按大小比，`2.mp3` 在 `10.mp3` 前面 */
internal fun compareNaturally(left: String, right: String): Int {
    var i = 0
    var j = 0
    while (i < left.length && j < right.length) {
        if (left[i].isDigit() && right[j].isDigit()) {
            val a = left.drop(i).takeWhile { it.isDigit() }
            val b = right.drop(j).takeWhile { it.isDigit() }
            val x = a.trimStart('0')
            val y = b.trimStart('0')
            val order = if (x.length != y.length) x.length.compareTo(y.length) else x.compareTo(y)
            if (order != 0) return order
            i += a.length
            j += b.length
        } else {
            val order = left[i].lowercaseChar().compareTo(right[j].lowercaseChar())
            if (order != 0) return order
            i++
            j++
        }
    }
    val rest = (left.length - i).compareTo(right.length - j)
    return if (rest != 0) rest else left.compareTo(right)
}
