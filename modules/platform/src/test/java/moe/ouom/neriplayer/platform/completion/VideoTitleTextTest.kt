package moe.ouom.neriplayer.platform.completion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTitleTextTest {
    @Test
    fun `characters are sorted by the kind of writing they belong to`() {
        assertEquals(
            listOf(Script.HAN, Script.HAN, Script.HAN, Script.KANA, Script.KANA, Script.HANGUL, Script.HANGUL, Script.LATIN, Script.LATIN, Script.OTHER),
            "晴㐀々あㇰ가ᄀa1 ".map { it.script() }
        )
    }

    @Test
    fun `descriptions are dropped and western words stay together`() {
        assertEquals(listOf("Shape of You Ed Sheeran", "江南"), "Shape of You Ed Sheeran 江南 光遇琴谱".titleWords())
        assertEquals(listOf("Taylor Swift Shake It Off"), "Taylor Swift Shake It Off动态鼓谱".titleWords())
        assertEquals(listOf("晴天"), "晴天 的 版".titleWords())
    }

    @Test
    fun `a line of lyrics is told from a name`() {
        assertTrue("也许未来遥远在光年之外我愿守候".looksLikeLyric())
        assertTrue("悬溺一响,纯爱登场".looksLikeLyric())
        assertTrue("一杯敬朝阳 一杯敬月光".looksLikeLyric())
        assertFalse("可可托海的牧羊人".looksLikeLyric())
        assertFalse("What Do You Mean?".looksLikeLyric())
        assertFalse("后来,再见".looksLikeLyric())
    }

    @Test
    fun `one wrong missing or extra character is still the same name`() {
        assertTrue("千千阕歌".almost("千千阙歌"))
        assertTrue("若月亮还没来".almost("若月亮没来"))
        assertTrue("若月亮没来".almost("若月亮还没来"))
        assertFalse("晴天啊".almost("晴天吧"))
        assertFalse("千千阕歌".almost("千千阙歌再见"))
        assertFalse("千山万水".almost("千千阙歌"))
    }

    @Test
    fun `eleven characters can still be a name`() {
        assertFalse("一二三四五六七八九十甲".looksLikeLyric())
        assertTrue("一二三四五六七八九十甲乙".looksLikeLyric())
    }

    @Test
    fun `a leading number without a dot may be the name`() {
        assertEquals("01", uncertainNumber("01 - 女王蜂"))
        assertEquals("01", uncertainNumber("０１ 女王蜂"))
        assertEquals(null, uncertainNumber("女王蜂"))
        assertEquals(null, uncertainNumber("01. 女王蜂"))
    }

    @Test
    fun `a name stands alone at either end and where the writing changes`() {
        assertTrue("晴天".standsAlone("晴天"))
        assertTrue("晴天Live".standsAlone("晴天"))
        assertTrue("MV晴天".standsAlone("晴天"))
        assertTrue("周杰伦 晴天".standsAlone("晴天"))
        assertFalse("大晴天".standsAlone("晴天"))
        assertFalse("晴天霹雳".standsAlone("晴天"))
        assertFalse("one more character is enough", "晴天霹".standsAlone("晴天"))
        assertFalse("晴天".standsAlone(" "))
    }
}
