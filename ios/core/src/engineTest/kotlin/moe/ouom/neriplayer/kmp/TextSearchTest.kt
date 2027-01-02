package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.SearchGroup
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.SongIndex
import moe.ouom.neriplayer.kmp.library.TextFilter
import moe.ouom.neriplayer.kmp.library.filterGroups
import moe.ouom.neriplayer.kmp.library.rankRows
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/** 拼音要用系统的表，在 PinyinSearchTest 里测 */
class TextSearchTest {
    private fun titled(id: String, title: String, artist: String = "歌手", album: String = "") =
        Song(Platform.NETEASE, id, title, artist, album)

    private suspend fun List<Song>.found(query: String) = SongIndex(this) { it }.find(query).map { this[it].id }

    @Test
    fun theClosestSongComesFirst() = runTest {
        val songs = listOf(
            titled("album", "Intro", album = "Rain"), titled("artist", "Intro", artist = "Rain"), titled("part", "After the Rain"),
            titled("start", "Rainbow"), titled("whole", "Rain"), titled("other", "Sun")
        )
        assertEquals(listOf("whole", "part", "start", "artist", "album"), songs.found("rain"))
        assertEquals(songs.map { it.id }, songs.found("  "))
    }

    @Test
    fun lettersLeftOutStillFindTheSong() = runTest {
        val songs = listOf(titled("1", "Beautiful Dreamer"), titled("2", "Café del Mar"), titled("3", "NeriPlayer"))
        assertEquals(listOf("1"), songs.found("beautful"))
        assertEquals(listOf("2"), songs.found("cafe"))
        assertEquals(listOf("3"), songs.found("np"))
        assertEquals(listOf("1"), songs.found("dreamer beau"), "几个词不分先后，都要对得上")
        assertEquals(emptyList(), songs.found("dreamer cafe"))
    }

    @Test
    fun everyNameOfASongCounts() = runTest {
        val songs = listOf(
            titled("1", "Illusionary Daytime").copy(subtitle = "幻昼"),
            titled("2", "合唱", artist = "甲 乙").copy(artists = listOf(ArtistRef("7", "甲"), ArtistRef("8", "乙"))),
            titled("3", "未命名").copy(platform = Platform.LOCAL, relativePath = "现场/2019 北京.flac")
        )
        assertEquals(listOf("1"), songs.found("幻昼"))
        assertEquals(listOf("2"), songs.found("乙"))
        assertEquals(listOf("3"), songs.found("北京"))
        assertEquals(listOf("3"), songs.found("现场"))
    }

    /** 编号里什么都有，只认整个的，不然搜个数字会带出一大片 */
    @Test
    fun anIdCountsOnlyAsAWhole() = runTest {
        val songs = listOf(titled("186016", "晴天"), titled("19", "1986"), titled("BV1xx411c7mD", "视频"))
        assertEquals(listOf("186016"), songs.found("186016"))
        assertEquals(listOf("BV1xx411c7mD"), songs.found("bv1xx411c7md"))
        assertEquals(emptyList(), songs.found("860"))
    }

    @Test
    fun punctuationIsFoundAsTyped() = runTest {
        val songs = listOf(titled("1", "???"), titled("2", "晴天"), titled("3", "为什么?"))
        assertEquals(listOf("1"), songs.found("??"))
        assertEquals(listOf("1", "3"), songs.found("?"))
        val everywhere = listOf(
            titled("old", "Night"), titled("subtitle", "Day").copy(subtitle = "!?"), titled("singer", "Duet").copy(artists = listOf(ArtistRef("7", "P!nk"))),
            titled("file", "未命名").copy(platform = Platform.LOCAL, relativePath = "现场/Help!.flac"), titled("none", "晴天")
        )
        val index = SongIndex(everywhere) { if (it.id == "old") it.copy(title = "Night!") else it }
        assertEquals(listOf(0, 1, 2, 3), index.find("!"), "和打字时比对的是同样几处")
    }

    @Test
    fun aRenamedSongIsStillFoundByItsOldName() = runTest {
        val phone = Device("手机") { 1_790_000_000_000L }
        phone.library.ensureFavorites()
        val original = titled("1", "Night Drive", artist = "Somebody")
        phone.library.addToPlaylist(phone.library.createPlaylist("跑步"), listOf(original))
        val edits = SongEditStore(phone.context)
        val songs = listOf(titled("2", "别的歌"), edits.save(original, SongEdit(title = "夜路", artist = "某人")))
        val index = SongIndex(songs, edits::unedited)
        for (query in listOf("夜路", "某人", "night", "somebody")) assertEquals(listOf(1), index.find(query), query)
    }

    @Test
    fun rowsAreRankedByWhatTheyAreCalled() {
        val rows = listOf(listOf("逐字歌词", "歌词"), listOf("歌词大小", "歌词"), listOf("均衡器", "音效", "Equalizer"))
        assertEquals(listOf(1, 0), rankRows("歌词", rows))
        assertEquals(listOf(2), rankRows("equalizer", rows))
        assertEquals(emptyList(), rankRows("网络", rows))
        assertEquals(listOf(0, 1, 2), rankRows(" ", rows))
    }

    /** 标点比不出像不像，不能因此把每一行都算上 */
    @Test
    fun rowsWithThatPunctuationAreFoundAsTyped() {
        val rows = listOf(listOf("晴天", "周杰伦"), listOf("为什么?", "某人"), listOf("别问", "谁?"))
        assertEquals(listOf(1, 2), rankRows(" ? ", rows))
        assertEquals(emptyList(), rankRows("!", rows))
    }

    @Test
    fun filtersNeedEveryWord() {
        fun matches(query: String, vararg texts: String) = TextFilter(query).matches(texts.toList())
        assertTrue(matches("BEYONCE live", "Beyoncé", "Live 2013"))
        assertTrue(matches("范特西　2001", "范特西", "2001"))
        assertFalse(matches("beyonce studio", "Beyoncé", "Live 2013"))
        assertTrue(matches("", "什么都行"))
        assertTrue(matches("ＡＢＣ", "abc"))
    }

    @Test
    fun groupsAreFoundByTheirNameFirstAndThenByTheirSongs() = runTest {
        val groups = listOf(SearchGroup(listOf("叶惠美", "2003"), "以父之名\n晴天"), SearchGroup(listOf("晴天合集"), "彩虹"), SearchGroup(listOf("七里香"), "借口"))
        assertEquals(listOf(1, 0), filterGroups("晴天", groups))
        assertEquals(listOf(0), filterGroups("2003 晴天", groups))
        assertEquals(listOf(0, 1, 2), filterGroups(" ", groups))
    }

    @Test
    fun playlistsKnowWhatIsInThem() = runTest {
        val phone = Device("手机") { 1_790_000_000_000L }
        phone.library.ensureFavorites()
        val running = phone.library.createPlaylist("跑步")
        phone.library.addToPlaylist(running, listOf(titled("1", "Illusionary Daytime", artist = "Shirfine", album = "幻想").copy(subtitle = "幻昼"), titled("2", "晴天")))
        assertEquals(mapOf(running to "Illusionary Daytime\n幻昼\nShirfine\n幻想\n晴天\n歌手"), phone.library.playlistTexts())
    }
}
