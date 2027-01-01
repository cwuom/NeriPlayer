package moe.ouom.neriplayer.data.model.heartbeat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DislikeSongKeysTest {

    @Test
    fun `keys of older versions are also read as the key of today`() {
        assertEquals(setOf("39175763|netease|", "netease:39175763"), dislikeSongKeys("39175763|netease|"))
        assertEquals(setOf("netease:39175763"), dislikeSongKeys("netease:39175763"))
        assertEquals("a name that is a number", setOf("123|a|b", "local:123"), dislikeSongKeys("123|a|b"))
    }

    @Test
    fun `the source of a stable key decides the platform`() {
        val sources = listOf("bilibili", "Bili", "youtube_music", "youtubeMusic", "ytmusic", " netease ", "subsonic", "__local_files__")
        assertEquals(
            listOf("bili", "bili", "youtube", "youtube", "youtube", "netease", "local", "local").map { "$it:7" },
            sources.map { canonicalSongKeyOrNull("7|$it|a|b") }
        )
    }

    @Test
    fun `other keys are not taken for a stable key`() {
        for (key in listOf("local:/music/a.flac", "海鸥|逃跑计划", "7|netease", "|netease|7", "7| |x", "")) assertNull(key, canonicalSongKeyOrNull(key))
    }
}
