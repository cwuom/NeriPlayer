package moe.ouom.neriplayer.ui.theme

import androidx.compose.ui.text.style.LineBreak
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhraseTypographyTest {
    @Test
    fun `only Japanese and Korean break lines at phrases`() {
        assertTrue(breaksLinesAtPhrases("ko"))
        assertTrue(breaksLinesAtPhrases("ja"))
        // 中文没有词界，按词换行会让每行参差不齐
        assertFalse(breaksLinesAtPhrases("zh"))
        assertFalse(breaksLinesAtPhrases("en"))
    }

    @Test
    fun `phrase breaking changes nothing but the line breaks`() {
        val phrased = CleanTypography.breakingAtPhrases()

        val styles = listOf(phrased.bodySmall, phrased.bodyLarge, phrased.titleMedium, phrased.headlineSmall, phrased.labelMedium)
        assertTrue(styles.all { it.lineBreak.wordBreak == LineBreak.WordBreak.Phrase })
        assertNotEquals(LineBreak.WordBreak.Phrase, CleanTypography.bodySmall.lineBreak.wordBreak)
        assertEquals(CleanTypography.bodySmall, phrased.bodySmall.copy(lineBreak = CleanTypography.bodySmall.lineBreak))
    }
}
