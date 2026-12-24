package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import moe.ouom.neriplayer.kmp.library.sortSongs
import moe.ouom.neriplayer.kmp.model.Song

/** 汉字转拼音用的是系统自带的表，只有苹果平台能测 */
class PinyinSortingTest {
    private fun titled(id: String, title: String) = song(id).copy(title = title)

    private fun sorted(songs: List<Song>, descending: Boolean) =
        sortSongs(songs, LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, descending), emptyMap())

    @Test
    fun chineseAndEnglishTitlesShareOneAlphabet() {
        val songs = listOf(titled("1", "晴天"), titled("2", "Quiet"), titled("3", "Rain"), titled("4", "安静"), titled("5", "  "), titled("6", "bad guy"))
        assertEquals(listOf("4", "6", "1", "2", "3", "5"), sorted(songs, descending = false).map { it.id })
        assertEquals(listOf("3", "2", "1", "6", "4", "5"), sorted(songs, descending = true).map { it.id }, "没有歌名的始终在末尾")
    }

    @Test
    fun aLongPlaylistSortsQuickly() {
        val songs = List(5_000) { index -> titled("$index", CharArray(6) { '\u4e00' + (index * 31 + it * 977) % 6_000 }.concatToString()) }
        val spent = measureTime { sorted(songs, descending = false) }
        println("sorted 5000 songs in $spent")
        assertTrue(spent.inWholeMilliseconds < 3_000, "took $spent")
    }
}
