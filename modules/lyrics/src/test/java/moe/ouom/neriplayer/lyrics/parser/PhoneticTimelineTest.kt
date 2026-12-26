package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneticTimelineTest {
    /** 各行长短差不多，只比长短是配不对的 */
    private val sung = listOf(
        "青い空を見上げて" to "aoi sora wo miagete",
        "小さな夢を描いた" to "chiisana yume o egaita",
        "風が窓を叩く朝" to "kaze ga mado wo tataku asa",
        "君の声が聞こえる" to "kimi no koe ga kikoeru",
        "新しい道を歩こう" to "atarashii michi wo arukō",
        "ファミレスで待ってた" to "famiresu de matteta",
        "ずっとそばにいるよ" to "zutto soba ni iru yo",
        "しゃぼん玉が飛んだ" to "syabondama ga tonda",
        "Stay with me tonight" to "Stay with me tonight",
        "星が静かに光る" to "hoshi ga shizuka ni hikaru"
    )
    private val original = sung.mapIndexed { index, (text, _) -> LyricEntry(text, index * 4_000L + 500L, index * 4_000L + 4_500L) }
    private val romaji = sung.map { it.second }
    private val starts = original.map { it.startTimeMs }

    private fun timesOf(lines: List<LyricEntry>) = lines.associate { it.text to it.startTimeMs }

    @Test
    fun `text without timestamps borrows the times of the original lines`() {
        val lines = parsePhoneticTimeline("\uFEFF" + romaji.joinToString("\n\n") { "$it  " }, original)
        assertEquals(romaji, lines.map { it.text })
        assertEquals(starts, lines.map { it.startTimeMs })
        assertEquals(original.map { it.endTimeMs }, lines.map { it.endTimeMs })
    }

    @Test
    fun `its own timestamps win over the original`() {
        val lines = parsePhoneticTimeline("[00:01.00]aoi\n[00:02.00]sora", original)
        assertEquals(mapOf("aoi" to 1_000L, "sora" to 2_000L), timesOf(lines))
    }

    @Test
    fun `tags and credits around the text take no line`() {
        val text = "[ti:Aoi Sora]\n[ar:Singer]\n作词：某人\n作曲：某人\n" + romaji.joinToString("\n")
        assertEquals(romaji.zip(starts).toMap(), timesOf(parsePhoneticTimeline(text, original)))
    }

    @Test
    fun `an extra title line in the original does not shift the rest`() {
        val titled = listOf(LyricEntry("青空", 0L, 500L)) + original
        assertEquals(romaji.zip(starts).toMap(), timesOf(parsePhoneticTimeline(romaji.joinToString("\n"), titled)))
    }

    @Test
    fun `credits in the original take no line`() {
        val credited = listOf(LyricEntry("作词：某人", 0L, 200L), LyricEntry("作曲：某人", 200L, 500L)) + original
        assertEquals(romaji.zip(starts).toMap(), timesOf(parsePhoneticTimeline(romaji.joinToString("\n"), credited)))
    }

    @Test
    fun `whichever line is missing only that line stays empty`() {
        for (missing in romaji) {
            val lines = parsePhoneticTimeline((romaji - missing).joinToString("\n"), original)
            assertEquals(missing, romaji.zip(starts).toMap() - missing, timesOf(lines))
        }
    }

    @Test
    fun `wherever an extra line is it is left out`() {
        for (at in 0..romaji.size) {
            val lines = parsePhoneticTimeline((romaji.take(at) + "uu uu uu uu" + romaji.drop(at)).joinToString("\n"), original)
            assertEquals("at $at", romaji.zip(starts).toMap(), timesOf(lines))
        }
    }

    @Test
    fun `chinese korean and russian lines are matched by their number of syllables`() {
        val songs = listOf(
            listOf("歌名", "我爱你", "你在远方等着我", "月亮照着小河", "回家") to
                listOf("wǒ ài nǐ", "nǐ zài yuǎn fāng děng zhe wǒ", "yuè liang zhào zhe xiǎo hé", "huí jiā"),
            listOf("제목입니다", "사랑해", "오늘도 너를 기다려") to listOf("saranghae", "oneuldo neoreul gidaryeo"),
            listOf("Название", "ёлка", "в лесу родилась") to listOf("yolka", "v lesu rodilas")
        )
        for ((lines, readings) in songs) {
            val timed = lines.mapIndexed { index, text -> LyricEntry(text, index * 1_000L, index * 1_000L + 900L) }
            val paired = parsePhoneticTimeline(readings.joinToString("\n"), timed)
            assertEquals(readings.mapIndexed { index, text -> text to (index + 1) * 1_000L }.toMap(), timesOf(paired))
        }
    }

    @Test
    fun `lines that match keep their place and the rest is filled in around them`() {
        val vowels = "あいうえお".mapIndexed { index, text -> LyricEntry("$text", index * 1_000L, index * 1_000L + 900L) }
        val after = parsePhoneticTimeline("u\nmmm\nhmm", vowels)
        assertEquals(mapOf("u" to 2_000L, "mmm" to 3_000L, "hmm" to 4_000L), timesOf(after))
        val before = parsePhoneticTimeline("mmm\nu", vowels)
        assertEquals(mapOf("mmm" to 0L, "u" to 2_000L), timesOf(before))
    }

    @Test
    fun `text that matches no line is kept in order`() {
        val lines = parsePhoneticTimeline("mmm\nhmm\nshh", original)
        assertEquals(starts.take(3), lines.map { it.startTimeMs })
    }

    @Test
    fun `other timed formats are never shown as text`() {
        for (text in listOf(
            "[500,3000]<0,300,0>aoi<300,300,0>sora", "1\n00:00:00,500 --> 00:00:04,000\naoi sora",
            "Dialogue: 0,0:00:00.50,0:00:04.00,Default,,0,0,0,,aoi sora", "<tt xmlns=\"http://www.w3.org/ns/ttml\">broken",
            "[00:01.00]\n[00:02.00]"
        )) assertTrue(text, parsePhoneticTimeline(text, original).isEmpty())
    }

    @Test
    fun `nothing is made up without text or without an original`() {
        assertTrue(parsePhoneticTimeline("", original).isEmpty())
        assertTrue(parsePhoneticTimeline("aoi sora", emptyList()).isEmpty())
        assertTrue(parsePhoneticTimeline("aoi sora", listOf(LyricEntry(" ", 0L, 1L))).isEmpty())
    }

    @Test
    fun `a text far too long to compare is paired in order`() {
        val many = List(4_000) { LyricEntry("空", it * 10L, it * 10L + 10L) }
        val lines = parsePhoneticTimeline(List(3_999) { "so" }.joinToString("\n"), many)
        assertEquals(many.take(3_999).map { it.startTimeMs }, lines.map { it.startTimeMs })
        val long = List(20) { LyricEntry("空".repeat(1_000), it * 10L, it * 10L + 10L) }
        val longLines = parsePhoneticTimeline(List(19) { "so ".repeat(1_000) }.joinToString("\n"), long)
        assertEquals(long.take(19).map { it.startTimeMs }, longLines.map { it.startTimeMs })
    }
}
