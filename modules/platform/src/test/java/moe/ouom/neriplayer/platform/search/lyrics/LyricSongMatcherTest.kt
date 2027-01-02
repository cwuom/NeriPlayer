package moe.ouom.neriplayer.platform.search.lyrics

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.search.lyricSearchKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricSongMatcherTest {
    private val words = lyricSearchKey("漂过清晨")
    private val proven = LyricSongCandidate("纸船", "某人 / 朋友", 7L, listOf("纸船漂过清晨的河"))
    private val matcher = LyricSongMatcher(listOf(proven), words)
    private val unchecked = LyricSongMatch(null, sameSong = true, proven = true)

    @Test
    fun `the same id is the same song whatever it is called now`() {
        val match = matcher.match(song("改过的名字", "").copy(channelId = "netease", audioId = "7"))

        assertTrue(match!!.sameSong)
        assertEquals("纸船漂过清晨的河", match.excerpt?.text)
    }

    @Test
    fun `title and artist decide for songs from other sources`() {
        assertTrue(matcher.match(song("紙船 (Live)", "朋友"))!!.sameSong)
        assertTrue(matcher.match(song("改名", "改名").copy(originalName = "纸船", originalArtist = "某人"))!!.sameSong)
        assertEquals("a shared title proves nothing", LyricSongMatch(null, sameSong = false), matcher.match(song("纸船", "别人")))
        assertFalse(matcher.match(song("纸船", ""))!!.sameSong)
        assertNull(matcher.match(song("纸飞机", "某人")))
    }

    @Test
    fun `a video title has to name both the song and the artist`() {
        assertTrue(matcher.match(song("【4K】某人 - 纸船 官方MV", "上传的人"))!!.sameSong)
        assertNull(matcher.match(song("纸船折法教程", "某人")))
        assertNull(matcher.match(song("纸船漂流记", "某人")))
        assertNull(matcher.match(song("某人 - 纸船漂流记", "上传的人")))
    }

    @Test
    fun `a short title inside another song of the same artist is not that song`() {
        val short = LyricSongMatcher(listOf(LyricSongCandidate("ME!", "Somebody", lines = listOf("漂过清晨"))), words)

        assertTrue(short.match(song("Somebody - ME! (Official Video)", "Channel"))!!.sameSong)
        assertNull(short.match(song("Somebody - Remember Summer (Official Video)", "Channel")))
        assertNull(short.match(song("Somebody - You Told Me Once (Official Video)", "Channel")))
    }

    @Test
    fun `a title proven by the first platform is kept on the next one, but its line is not passed on`() {
        val others = List(5) { LyricSongCandidate("歌名$it", "歌手$it") }
        val answer = others + LyricSongCandidate("灯塔", "别人", lines = listOf("夜里的海")) + LyricSongCandidate("纸船 (Live)", "翻唱的人")
        val next = LyricSongMatcher(answer, words, earlier = matcher)

        assertEquals("another song may share the title", LyricSongMatch(null, sameSong = true), next.match(song("纸船", "翻唱的人")))
        assertEquals("not checked", LyricSongMatch(null, sameSong = true), next.match(song("歌名2", "歌手2")))
        assertNull("only the first few without lyrics count", next.match(song("歌名3", "歌手3")))
        assertNull("its lyrics do not have the words", next.match(song("灯塔", "别人")))
        assertEquals(proven, LyricSongMatcher(emptyList(), words, earlier = matcher).proven)
    }

    @Test
    fun `a title with an ampersand matches itself`() {
        val both = LyricSongMatcher(listOf(LyricSongCandidate("Boat & Tide", "Somebody", lines = listOf("漂过清晨"))), words)

        assertTrue(both.match(song("Boat & Tide", "Somebody"))!!.sameSong)
        assertTrue(both.match(song("Boat and Tide (Live)", "Somebody"))!!.sameSong)
    }

    @Test
    fun `a title with a word for live in it is found as it is written`() {
        val concert = LyricSongMatcher(listOf(LyricSongCandidate("想去演唱会", "某人")), words)

        assertTrue(concert.match(song("想去演唱会", "某人"))!!.sameSong)
        assertTrue(concert.match(song("想去演唱會 (Live)", "某人"))!!.sameSong)
        val live = LyricSongMatcher(listOf(LyricSongCandidate("想去演唱会 (Live)", "某人")), words)
        assertTrue(live.match(song("想去演唱会", "某人"))!!.sameSong)
        assertNull(concert.match(song("想去海边", "某人")))
    }

    @Test
    fun `another song with the same title does not borrow the line`() {
        val other = LyricSongCandidate("纸船", "别人", 9L, listOf("夜里的海"))
        val both = LyricSongMatcher(listOf(proven, other), words)

        assertEquals(setOf(7L), both.neteaseIds)
        assertFalse(both.match(song("纸船", "别人").copy(channelId = "netease", audioId = "9"))!!.sameSong)
    }

    @Test
    fun `a version whose own lyrics lack the words is not confirmed by the original`() {
        val instrumental = LyricSongCandidate("纸船 (伴奏)", "某人", 9L, listOf("纯音乐，请欣赏"))
        val both = LyricSongMatcher(listOf(proven, instrumental), words)

        assertEquals(LyricSongMatch(null, sameSong = false), both.match(song("纸船 (伴奏)", "某人"), neteaseId = 9L))
        val alone = LyricSongMatcher(listOf(instrumental), words)
        assertEquals("nothing better, so it is shown as not checked", LyricSongMatch(null, sameSong = true), alone.match(song("纸船", "某人"), neteaseId = 9L))
        assertEquals("a version the platform did not mention still counts", unchecked, both.match(song("纸船 (Live)", "某人"), neteaseId = 10L))
    }

    @Test
    fun `only the song with the proven id shows the line`() {
        assertEquals("纸船漂过清晨的河", matcher.match(song("纸船", "某人"), neteaseId = 7L)!!.excerpt?.text)
        listOf(
            song("纸船", "某人"), song("纸船 (Live)", "某人"), song("纸船", "某人 (粤语)"), song("某人 - 纸船 官方MV", "上传的人")
        ).forEach { assertEquals("${it.name} ${it.artist}", unchecked, matcher.match(it)) }
        assertEquals("another id may be another recording", unchecked, matcher.match(song("纸船", "某人"), neteaseId = 11L))
    }

    @Test
    fun `a known id without lyrics is the proven song when the platform names it so`() {
        val live = LyricSongCandidate("纸船 (Live)", "某人", 10L)
        val cover = LyricSongCandidate("纸船", "别人", 11L)
        val all = LyricSongMatcher(listOf(proven, live, cover), words)

        assertEquals(unchecked, all.match(song("纸船 (Live)", "某人"), neteaseId = 10L))
        assertEquals("the file itself says nothing", unchecked, all.match(song("01", ""), neteaseId = 10L))
        assertEquals("another artist", LyricSongMatch(null, sameSong = true), all.match(song("01", ""), neteaseId = 11L))
    }

    @Test
    fun `an imported file can bring its own platform id`() {
        assertTrue(matcher.match(song("01", ""), neteaseId = 7L)!!.sameSong)
    }

    @Test
    fun `the platform is asked for lyrics, not for titles`() = runBlocking {
        val asked = mutableListOf<Triple<String, Int, Int>>()
        val source = NeteaseLyricSongSource { words, type, limit -> asked += Triple(words, type, limit); "{}" }

        assertEquals(emptyList<LyricSongCandidate>(), source.search("漂过清晨"))
        assertEquals(listOf(Triple("漂过清晨", 1006, 30)), asked)
    }

    @Test
    fun `candidates without the words are ignored once one is proven`() {
        val similar = LyricSongCandidate("灯塔", "别人", 3L, listOf("夜里的海"))
        val mixed = LyricSongMatcher(listOf(similar, proven), words)

        assertEquals(proven, mixed.proven)
        assertNull(mixed.match(song("灯塔", "别人")))
        assertEquals(setOf(7L), mixed.neteaseIds)
    }

    @Test
    fun `without lyrics to compare only the first few with a matching artist count`() {
        val names = List(20) { LyricSongCandidate("歌名$it", "歌手$it") }
        val unproven = LyricSongMatcher(names, words)

        assertNull(unproven.proven)
        assertNotNull(unproven.match(song("歌名3", "歌手3")))
        assertNull("the title alone proves nothing", unproven.match(song("歌名3", "别人")))
        assertNull(unproven.match(song("歌名15", "歌手15")))
    }

    @Test
    fun `no candidates match nothing`() {
        val empty = LyricSongMatcher(listOf(LyricSongCandidate("……", "某人")), words)

        assertTrue(empty.isEmpty)
        assertNull(empty.proven)
        assertNull(empty.match(song("……", "某人")))
    }

    @Test
    fun `search replies give names, ids and lines without markup`() {
        val songs = parseNeteaseLyricSongs(
            """{"code":200,"result":{"songs":[
                {"id":7,"name":"纸船","ar":[{"id":1,"name":"某人"},{"id":2,"name":"朋友"}],"lyrics":["纸船<b>漂过清晨</b>的河",""]},
                {"id":8,"name":"没有歌词","ar":[]},
                {"id":0,"name":"没有编号"}
            ]}}"""
        )

        assertEquals(listOf(proven, LyricSongCandidate("没有歌词", "", 8L)), songs)
        assertEquals(emptyList<LyricSongCandidate>(), parseNeteaseLyricSongs("""{"code":200,"result":{}}"""))
    }

    private fun song(name: String, artist: String) = SongItem(
        id = 1L, name = name, artist = artist, album = "", albumId = 0L, durationMs = 0L, coverUrl = null
    )
}
