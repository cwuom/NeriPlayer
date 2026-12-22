package moe.ouom.neriplayer.platform.completion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTitleReaderTest {
    private fun queries(title: String, uploader: String = "搬运工") = readVideoTitle(title, uploader).queries

    @Test
    fun `a quoted title is searched together with the name next to it`() {
        assertEquals(listOf("晴天 周杰伦", "晴天 搬运工", "晴天"), queries("周杰伦《晴天》MV 官方完整版 4K"))
        assertEquals("アイドル YOASOBI", queries("YOASOBI「アイドル」 Official Music Video").first())
        assertEquals("演员 薛之谦", queries("薛之谦：《演员》").first())
    }

    @Test
    fun `words about the video never reach the search`() {
        assertEquals("周杰伦 晴天", queries("【4K修复】周杰伦 - 晴天MV 2160P修复版").first())
        assertEquals("Taylor Swift Shake It Off", queries("Taylor Swift - Shake It Off (Official Video)").first())
        assertEquals("晴天 周杰伦", queries("【Hi-Res无损】晴天 周杰伦").first())
    }

    @Test
    fun `brackets that hold the singer are kept`() {
        val reading = readVideoTitle("【周杰伦】晴天", "搬运工")

        assertEquals(listOf("晴天", "晴天 周杰伦", "晴天 搬运工"), reading.queries)
        assertTrue(reading.names("晴天"))
        assertTrue(reading.names("晴天 (Live)"))
        assertFalse(reading.names("天"))
    }

    @Test
    fun `a title with nothing but quality words gives nothing to search for except the uploader`() {
        assertEquals(listOf("搬运工"), queries("【4K】官方MV"))
        assertTrue(queries("【4K】官方MV", uploader = "").isEmpty())
    }

    @Test
    fun `covers are recognised without tripping over other words`() {
        assertTrue(isCoverVideo("【翻唱】晴天"))
        assertTrue(isCoverVideo("晴天 Cover: 周杰伦"))
        assertFalse(isCoverVideo("Recovery - Eminem"))
        assertFalse(isCoverVideo("Discover"))
    }
}
