package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class EnhancedLrcExportTest {
    @Test
    fun `whole song uses original text and real word times including gaps and final end`() {
        val entries = listOf(
            LyricEntry("云和风", 1000, 2800, listOf(
                WordTiming(1100, 1350, 1), WordTiming(1500, 2000, 1), WordTiming(2000, 2800, 1)
            ), translation = "not exported"),
            LyricEntry("Ordinary line", 4000, 5000)
        )
        val expected = "[00:01.00]<00:01.10>云<00:01.35><00:01.50>和<00:02.00>风<00:02.80>\n" +
            "[00:04.00]Ordinary line"
        val exported = entries.toEnhancedLrcText()
        assertEquals(expected, exported)
        val parsed = parseNeteaseLrc(exported)
        assertEquals(entries.map { it.text }, parsed.map { it.text })
        assertEquals(entries.first().words, parsed.first().words)
    }

    @Test
    fun `offset is removed and negative times clamp to zero`() {
        val entries = listOf(
            LyricEntry("甲乙", 100, 1600, listOf(WordTiming(100, 1000, 1), WordTiming(1000, 1600, 1)))
        )
        assertEquals("[00:00.00]<00:00.00>甲<00:00.50>乙<00:01.10>", entries.toEnhancedLrcText(500))
        assertEquals("[00:00.60]<00:00.60>甲<00:01.50>乙<00:02.10>", entries.toEnhancedLrcText(-500))
    }

    @Test
    fun `shared UTF16 slicing preserves emoji spaces and leftover text`() {
        val line = LyricEntry("🌱 A", 60123, 62000, listOf(WordTiming(60123, 61000, 2), WordTiming(61000, 62000, 1)))
        assertEquals("[01:00.12]<01:00.12>🌱<01:01.00> A<01:02.00>", listOf(line).toEnhancedLrcText())
    }

    @Test
    fun `timestamps use ASCII digits regardless of device language`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar"))
            assertEquals("[01:02.34]a b", listOf(LyricEntry("a\nb", 62349, 64000)).toEnhancedLrcText())
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `empty and blank timed rows export as plain LRC markers without tag text on reload`() {
        val yrc = """
            [1000,1500](1000,1500,0)Hello
            [2500,500](2500,500,0)
            [5000,1000](5000,1000,0)World
        """.trimIndent()
        val parsedYrc = parseNeteaseYrc(yrc)
        val exported = parsedYrc.toEnhancedLrcText()
        assertEquals(
            "[00:01.00]<00:01.00>Hello<00:02.50>\n[00:02.50]\n[00:05.00]<00:05.00>World<00:06.00>",
            exported
        )
        val reloaded = parseNeteaseLrc(exported)
        assertEquals(listOf("Hello", "World"), reloaded.map { it.text })

        val blankTimed = listOf(
            LyricEntry(" ", 3000, 3500, listOf(WordTiming(3000, 3500, 1)))
        )
        assertEquals("[00:03.00]", blankTimed.toEnhancedLrcText())
    }
}
