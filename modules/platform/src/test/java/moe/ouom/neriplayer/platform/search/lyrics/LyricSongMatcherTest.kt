package moe.ouom.neriplayer.platform.search.lyrics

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
        assertFalse(matcher.match(song("纸船", "别人"))!!.sameSong)
        assertFalse(matcher.match(song("纸船", ""))!!.sameSong)
        assertNull(matcher.match(song("纸飞机", "某人")))
    }

    @Test
    fun `a video title has to name both the song and the artist`() {
        assertTrue(matcher.match(song("【4K】某人 - 纸船 官方MV", "上传的人"))!!.sameSong)
        assertNull(matcher.match(song("纸船折法教程", "某人")))
        assertNull(matcher.match(song("纸船漂流记", "某人")))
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
