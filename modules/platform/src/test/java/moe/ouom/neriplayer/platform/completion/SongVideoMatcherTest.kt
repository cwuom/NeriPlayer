package moe.ouom.neriplayer.platform.completion

import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongVideoMatcherTest {
    private fun track(name: String, singer: String, cover: String? = null) =
        CatalogTrack(SongSearchInfo("1", name, singer, "3:00", MusicPlatform.QQ_MUSIC, null, cover))

    @Test
    fun `a singer is known by every way the name is written`() {
        assertTrue("邓紫棋" in track("泡沫", "G.E.M.邓紫棋").singers.single())
        assertTrue("防弹少年团" in track("Dynamite", "BTS (防弹少年团)").singers.single())
        assertEquals(2, track("向云端", "小霞/海洋Bo").singers.size)
    }

    @Test
    fun `placeholders and a singer named like the song say nothing about who sings`() {
        assertTrue(track("晴天", "群星").singers.isEmpty())
        assertTrue(track("晴天", "").singers.isEmpty())
        assertEquals(listOf(emptySet<String>()), track("HANA", "HANA").singers)
    }

    @Test
    fun `a blank cover is no cover`() {
        assertEquals("https://example.com/a.jpg", track("晴天", "周杰伦", "https://example.com/a.jpg").coverUrl)
        assertNull(track("晴天", "周杰伦", " ").coverUrl)
        assertNull(track("晴天", "周杰伦").coverUrl)
    }

    @Test
    fun `a whole video title in the catalog is recognised`() {
        assertTrue(track("【无损】周杰伦《晴天》", "周杰伦").isVideoTitle)
        assertFalse(track("晴天 (Live)", "周杰伦").isVideoTitle)
    }

    @Test
    fun `cover videos are told by what the title says`() {
        listOf("【翻唱】晴天", "晴天（原唱：周杰伦）", "晴天 cover 周杰伦", "晴天 covered by 小明").forEach { assertTrue(it, isCoverVideo(it)) }
        listOf("晴天 原唱最好听", "Discovery", "晴天").forEach { assertFalse(it, isCoverVideo(it)) }
    }
}
