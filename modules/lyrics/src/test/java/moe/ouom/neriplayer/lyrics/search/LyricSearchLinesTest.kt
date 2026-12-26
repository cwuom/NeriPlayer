package moe.ouom.neriplayer.lyrics.search

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricSearchLinesTest {
    @Test
    fun `timed lyrics are searched without timestamps and credits`() {
        val tracks = lyricSearchTracks("[00:00.00]作词 : 某人\n[00:01.00]作曲 : 某人\n[00:12.00]纸船漂过\n[00:15.00]清晨的河")

        assertEquals(listOf(listOf("纸船漂过", "清晨的河")), tracks)
    }

    @Test
    fun `word timed lyrics give the same lines`() {
        val tracks = lyricSearchTracks("[12000,2000](12000,500,0)纸(12500,500,0)船(13000,1000,0)漂过")

        assertEquals(listOf(listOf("纸船漂过")), tracks)
    }

    @Test
    fun `the translation is a track of its own`() {
        val tracks = lyricSearchTracks("[00:12.00]Paper boats", "[00:12.00]纸船")

        assertEquals(listOf(listOf("Paper boats"), listOf("纸船")), tracks)
    }

    @Test
    fun `lyrics without timestamps keep their lines`() {
        val tracks = lyricSearchTracks("[ti:标题]\n纸船漂过\n\n  清晨的河 \n{\"t\":0}")

        assertEquals(listOf(listOf("纸船漂过", "清晨的河")), tracks)
    }

    @Test
    fun `credits are not searched when there are no timestamps either`() {
        val tracks = lyricSearchTracks("作词：某人\n作曲：某人\n纸船漂过\n他说：清晨的河")

        assertEquals(listOf(listOf("纸船漂过", "他说：清晨的河")), tracks)
    }

    @Test
    fun `a piece without words is not found by the names in its credits`() {
        assertEquals(emptyList<List<String>>(), lyricSearchTracks("[00:00.00]作曲 : 某人\n[00:05.00]纯音乐，请欣赏", "作曲：某人\n编曲：某人"))
    }

    @Test
    fun `missing lyrics give nothing`() {
        assertEquals(emptyList<List<String>>(), lyricSearchTracks(null, "", "  ", "[ti:标题]"))
    }
}
