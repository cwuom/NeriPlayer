package moe.ouom.neriplayer.ui.bigscreen.player

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LoadedLyricsState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BigPlayerLyricsTest {
    private fun state(vararg texts: String) = LoadedLyricsState(
        rawLyrics = null, rawTranslatedLyrics = null, rawPhoneticLyrics = null,
        lyrics = texts.mapIndexed { index, text -> LyricEntry(text, index * 1_000L, index * 1_000L + 900L) },
        translatedLyrics = emptyList(), phoneticLyrics = emptyList(),
        plainLyrics = emptyList(), plainTranslatedLyrics = emptyList(), embeddedPhoneticLyrics = emptyList()
    )

    /** 这种歌封面放到正中间，不留一行孤零零的字 */
    @Test
    fun `a song with nothing to sing counts as empty`() {
        assertTrue(BigLyrics(state(), 0L).isEmpty)
        assertTrue(BigLyrics(state("纯音乐，请欣赏"), 0L).isEmpty)
        assertFalse(BigLyrics(state("作词 : 井迪", "我们啊 爱得沉重"), 0L).isEmpty)
    }

    /** 转成繁体以后那句话就认不出来了 */
    @Test
    fun `the notice is recognised before its script is converted`() {
        assertTrue(BigLyrics(state("純音樂，請欣賞"), 0L, read = state("纯音乐，请欣赏")).isEmpty)
    }
}
