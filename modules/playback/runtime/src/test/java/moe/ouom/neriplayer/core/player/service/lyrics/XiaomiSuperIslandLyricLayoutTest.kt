package moe.ouom.neriplayer.core.player.service.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XiaomiSuperIslandLyricLayoutTest {
    @Test
    fun takeByWeight_keepsConfiguredCjkCharacterCount() {
        assertEquals(
            "一二三四五六七",
            XiaomiSuperIslandLyricLayout.takeByWeight("一二三四五六七八九", 14)
        )
    }

    @Test
    fun splitFullLyric_keepsAContiguousPrefixAcrossBothColumns() {
        val lyric = "爱只能在回忆里完整"
        val split = XiaomiSuperIslandLyricLayout.splitFullLyric(
            text = lyric,
            showLeftCover = true,
            leftMaxWeight = 12,
            rightMaxWeight = 14
        )

        assertTrue(split.left.isNotBlank())
        assertTrue(split.right.isNotBlank())
        assertTrue(lyric.startsWith(split.left + split.right))
    }

    @Test
    fun splitFullLyric_balancesBothColumnsAndDropsWhatDoesNotFit() {
        fun split(text: String, cover: Boolean = true, left: Int = 12, right: Int = 14) =
            XiaomiSuperIslandLyricLayout.splitFullLyric(text, cover, left, right)
        fun columns(left: String, right: String) = XiaomiSuperIslandLyricLayout.Split(left, right)

        assertEquals(columns("Hell", "o world"), split("  Hello world  "))
        assertEquals(columns("爱只能在", "回忆里完整"), split("爱只能在回忆里完整"))
        assertEquals(columns("Never gonna gi", "ve you up, never g"), split("Never gonna give you up, never gonna let you down"))
        assertEquals(columns("君の name は", "何ですか"), split("君の name は 何ですか", cover = false))
        assertEquals(columns("a", ""), split("a"))
    }

    @Test
    fun takeByWeight_doesNotSkipAnOverflowingCharacter() {
        assertEquals("ab", XiaomiSuperIslandLyricLayout.takeByWeight("ab你c", 3))
    }
}
