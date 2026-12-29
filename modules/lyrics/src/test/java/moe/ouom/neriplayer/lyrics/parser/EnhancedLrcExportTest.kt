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
        assertEquals("[nerishift:500]\n[00:00.00]<00:00.00>甲<00:00.50>乙<00:01.10>", entries.toEnhancedLrcText(500))
        assertEquals("[nerishift:-500]\n[00:00.60]<00:00.60>甲<00:01.50>乙<00:02.10>", entries.toEnhancedLrcText(-500))
    }

    @Test
    fun `a song that plays its own exported file shows every line as early as before and not earlier`() {
        val entries = listOf(
            LyricEntry("云和", 10_000, 11_500, listOf(WordTiming(10_000, 10_700, 1), WordTiming(10_900, 11_500, 1))),
            LyricEntry("Ordinary line", 14_000, 15_000)
        )
        for (offset in listOf(1_000L, 0L, -700L)) {
            val exported = entries.toEnhancedLrcText(offset)
            val reloaded = parseNeteaseLyricsAuto(exported)
            assertEquals("offset $offset", entries.map { it.startTimeMs to it.words }, reloaded.map { it.startTimeMs to it.words })
            assertEquals("exporting it again changes nothing", exported, reloaded.toEnhancedLrcText(offset))
        }
    }

    /** Whatever offset applies when the file is played has to act on the original times, not on the shifted ones. */
    @Test
    fun `an offset changed after the export moves the exported file like the original lyrics`() {
        val original = listOf(LyricEntry("Hello", 10_000, 12_000), LyricEntry("World", 14_000, 19_000))
        val exported = original.toEnhancedLrcText(1_000)
        assertEquals(1_000L, exportedLrcShiftMs(exported))
        assertEquals("other players get the corrected times", "[00:09.00]Hello\n[00:13.00]World", exported.substringAfter('\n'))
        val shownWith300 = original.toEnhancedLrcText(300).substringAfter('\n')
        assertEquals(shownWith300, parseNeteaseLrc(exported).toEnhancedLrcText(300).substringAfter('\n'))
    }

    @Test
    fun `an LRC made by another player keeps its times`() {
        val lrc = "[ti:Song]\n[offset:500]\n[00:09.00]Hello\n[00:13.00]World"
        assertEquals(0L, exportedLrcShiftMs(lrc))
        assertEquals(listOf(9_000L, 13_000L), parseNeteaseLrc(lrc).map { it.startTimeMs })
    }

    /** Lines before the offset have no place left in the file; they come back where playback starts. */
    @Test
    fun `a line sung before the offset is still shown from the first moment`() {
        val entries = listOf(LyricEntry("甲", 400, 1_600, listOf(WordTiming(400, 1_600, 1))))
        val reloaded = parseNeteaseLrc(entries.toEnhancedLrcText(1_000)).single()
        assertEquals(listOf(WordTiming(1_000, 1_600, 1)), reloaded.words)
    }

    @Test
    fun `two voices that start together stay two lines after a reload`() {
        val lead = LyricEntry("春风吹", 1_000, 2_500, List(3) { WordTiming(1_000L + it * 500, 1_500L + it * 500, 1) })
        val both = LyricEntry("一起唱", 1_000, 2_400)
        val reloaded = parseNeteaseLrc(listOf(lead, both, both).toEnhancedLrcText())
        assertEquals(listOf("春风吹", "一起唱", "一起唱"), reloaded.map { it.text })
        assertEquals(listOf(null, null, null), reloaded.map { it.translation })
        assertEquals(listOf(WordTiming(1_000, 2_400, 3)), reloaded.last().words)
    }

    @Test
    fun `lines that only start together in the file are not taken for a translation`() {
        val early = LyricEntry("甲", 200, 600, listOf(WordTiming(200, 600, 1)))
        val next = LyricEntry("乙", 700, 3_000)
        val exported = listOf(early, LyricEntry("", 650, 650), next).toEnhancedLrcText(1_000)
        assertEquals("[nerishift:1000]\n[00:00.00]<00:00.00>甲<00:00.00>\n[00:00.00]\n[00:00.00]<00:00.00>乙<00:02.00>", exported)
        assertEquals(listOf("甲" to null, "乙" to null), parseNeteaseLrc(exported).map { it.text to it.translation })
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
