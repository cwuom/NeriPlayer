package moe.ouom.neriplayer.platform.netease.mapping

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseAudioMatchMappingTest {

    @Test
    fun `a match keeps the song details and where the sound starts`() {
        val matches = parseNeteaseAudioMatches(
            """{"code":200,"data":{"type":1,"noMatchReason":0,"result":[
                {"startTime":40020,"song":{"id":7,"name":"示例歌曲","duration":222320,"popularity":95.0,
                  "artists":[{"id":8,"name":"示例歌手"},{"id":9,"name":"另一位"}],
                  "album":{"id":10,"name":"示例专辑","picUrl":"http://p1.music.126.net/a.jpg"}}}
            ]}}"""
        )

        val match = matches.single()
        assertEquals(40_020L, match.startTimeMs)
        assertEquals(95, match.popularity)
        assertEquals("示例歌曲", match.song.name)
        assertEquals("示例歌手 / 另一位", match.song.artist)
        assertEquals("示例专辑", match.song.album)
        assertEquals(222_320L, match.song.durationMs)
        assertEquals("https://p1.music.126.net/a.jpg", match.song.coverUrl)
        assertEquals("netease", match.song.channelId)
    }

    @Test
    fun `nothing recognised is an empty list`() {
        assertTrue(parseNeteaseAudioMatches("""{"code":200,"data":{"type":0,"noMatchReason":10}}""").isEmpty())
        assertTrue(parseNeteaseAudioMatches("""{"code":200}""").isEmpty())
    }

    @Test
    fun `broken entries are skipped and odd popularity is bounded`() {
        val matches = parseNeteaseAudioMatches(
            """{"code":200,"data":{"result":[
                {"startTime":1}, 7, {"song":{"id":0,"name":"no id"}},
                {"song":{"id":3,"name":"kept","popularity":250}}
            ]}}"""
        )

        assertEquals(listOf(3L), matches.map { it.song.id })
        assertEquals(100, matches.single().popularity)
        assertNull("a missing position is not the start of the song", matches.single().startTimeMs)
    }
}
