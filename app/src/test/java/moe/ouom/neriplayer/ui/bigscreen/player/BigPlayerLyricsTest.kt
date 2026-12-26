package moe.ouom.neriplayer.ui.bigscreen.player

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BigPlayerLyricsTest {
    private fun lines(vararg texts: String) = texts.mapIndexed { index, text -> LyricEntry(text, index * 1_000L, index * 1_000L + 900L) }

    /** 这种歌封面放到正中间，不留一行孤零零的字 */
    @Test
    fun `an instrumental notice is not something to sing`() {
        assertTrue(nothingToSing(emptyList()))
        assertTrue(nothingToSing(lines("纯音乐，请欣赏")))
        assertTrue(nothingToSing(lines("作曲 : AniFace", "", "此歌曲为没有填词的纯音乐，请您欣赏")))
    }

    @Test
    fun `one real line is enough to show the lyrics`() {
        assertFalse(nothingToSing(lines("作词 : 井迪", "我们啊 爱得沉重")))
        assertFalse(nothingToSing(lines("hello goodbye")))
    }
}
