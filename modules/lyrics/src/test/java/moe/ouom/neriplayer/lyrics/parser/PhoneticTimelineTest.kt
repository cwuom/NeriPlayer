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

    /** 每行原文唱四秒，返回每行音译配到了哪一行原文 */
    private fun pairs(original: List<String>, vararg phonetic: String): Map<String, String> {
        val timed = original.mapIndexed { index, text -> LyricEntry(text, index * 4_000L, index * 4_000L + 4_000L) }
        return parsePhoneticTimeline(phonetic.joinToString("\n"), timed).associate { it.text to original[(it.startTimeMs / 4_000L).toInt()] }
    }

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
    fun `one line missing and another one added do not shift the rest`() {
        for (added in listOf("(Oh oh)", "(la la la la)", "(sayonara)")) for (missing in romaji) for (at in 0..romaji.size) {
            val text = (romaji.take(at) + added + romaji.drop(at) - missing).joinToString("\n")
            val lines = parsePhoneticTimeline(text, original).filter { it.text in romaji }
            assertEquals("$added at $at without $missing", romaji.zip(starts).toMap() - missing, timesOf(lines))
        }
    }

    @Test
    fun `text that is no reading of the original stays in order`() {
        val translation = listOf("I looked up at the blue sky", "I drew a tiny dream", "Morning wind taps the window", "I can hear your voice",
            "Let us walk a new road", "I waited at the diner", "I am always beside you", "A soap bubble flew away", "Stay here", "Stars shine quietly")
        assertEquals(translation.zip(starts).toMap(), timesOf(parsePhoneticTimeline(translation.joinToString("\n"), original)))
    }

    @Test
    fun `a short title in kanji does not take the reading of a line in kana`() {
        assertEquals(mapOf("kimi to" to "きみと", "aruku" to "あるく"), pairs(listOf("夜空", "きみと", "あるく"), "kimi to", "aruku"))
        assertEquals(mapOf("nee" to "ねえ", "kimi no koe" to "きみのこえ"), pairs(listOf("星空", "ねえ", "きみのこえ"), "nee", "kimi no koe"))
    }

    @Test
    fun `a title above lines that are mostly kanji does not shift them`() {
        val sung = listOf("青い空" to "aoi sora", "白い雲" to "shiroi kumo", "赤い糸" to "akai ito", "星が光る" to "hoshi ga hikaru",
            "君の声" to "kimi no koe", "雨の中" to "ame no naka", "夢の中で" to "yume no naka de", "きっと" to "kitto")
        val expected = sung.associate { (text, reading) -> reading to text }
        for (title in listOf("夜空", "星空", "桜", "最後の夏")) {
            assertEquals(title, expected, pairs(listOf(title) + sung.map { it.first }, *expected.keys.toTypedArray()))
        }
    }

    @Test
    fun `long vowels are recognised however they are written`() {
        val sung = listOf("どこ", "きょうも", "スーパー", "なにもない")
        for (today in listOf("kyō mo", "kyou mo")) {
            assertEquals(mapOf(today to "きょうも", "sūpā" to "スーパー", "nani mo nai" to "なにもない"), pairs(sung, today, "sūpā", "nani mo nai"))
        }
    }

    @Test
    fun `syllables written without a space are counted one by one`() {
        val korean = listOf("고마워", "좋아해", "우리", "사랑해")
        assertEquals(mapOf("gomawo" to "고마워", "joahae" to "좋아해", "saranghae" to "사랑해"), pairs(korean, "gomawo", "joahae", "saranghae"))
        assertEquals(mapOf("wǒàinǐ" to "我爱你", "zàiyìqǐ" to "在一起"), pairs(listOf("相遇", "我爱你", "在一起"), "wǒàinǐ", "zàiyìqǐ"))
        assertEquals(mapOf("ruònǐānhǎo" to "若你安好", "wǒbiànshìqíngtiān" to "我便是晴天"),
            pairs(listOf("小情歌", "若你安好", "我便是晴天"), "ruònǐānhǎo", "wǒbiànshìqíngtiān"))
    }

    @Test
    fun `korean lines are matched by their vowels whichever way they are spelled`() {
        val sung = listOf("하늘", "오늘", "우리", "함께", "어디에", "괜찮아")
        for (readings in listOf(listOf("oneul", "uri", "hamkke", "eodie", "gwaenchana"), listOf("onul", "uri", "hamkke", "odie", "gwenchana"))) {
            assertEquals(readings.zip(sung.drop(1)).toMap(), pairs(sung, *readings.toTypedArray()))
        }
    }

    @Test
    fun `translations written at the same time as the original take no line`() {
        for (translations in listOf(listOf("谢谢你", "再见", "再会"), listOf("Thank you", "Goodbye", "See you"))) {
            val lines = listOf("ありがとう", "さようなら", "またね").zip(translations)
            val original = lines.flatMapIndexed { index, (sung, translated) ->
                listOf(sung, translated).map { LyricEntry(it, index * 4_000L, index * 4_000L + 4_000L) }
            }
            val expected = mapOf("arigatou" to 0L, "sayounara" to 4_000L, "mata ne" to 8_000L)
            assertEquals(expected, timesOf(parsePhoneticTimeline("arigatou\nsayounara\nmata ne", original)))
        }
    }

    @Test
    fun `a few translated lines among many others take no line either`() {
        val sparse = listOf("さよなら" to 1_000L, "再见" to 1_000L, "明日" to 4_000L, "またね" to 7_000L).map { (text, at) -> LyricEntry(text, at, at + 900L) }
        val expected = mapOf("sayonara" to 1_000L, "ashita" to 4_000L, "mata ne" to 7_000L)
        assertEquals(expected, timesOf(parsePhoneticTimeline("sayonara\nashita\nmata ne", sparse)))
    }

    @Test
    fun `a song sung by two people throughout keeps every line`() {
        val duet = listOf("きみ" to 0L, "そら" to 0L, "またね" to 4_000L, "さよなら" to 4_000L).map { (text, at) -> LyricEntry(text, at, at + 900L) }
        val lines = parsePhoneticTimeline("kimi\nsora\nmata ne\nsayonara", duet)
        assertEquals(mapOf("kimi" to 0L, "sora" to 0L, "mata ne" to 4_000L, "sayonara" to 4_000L), timesOf(lines))
    }

    @Test
    fun `two singers at the same time each keep their line`() {
        val duet = original.take(4) + LyricEntry("ずっとそばに", original[3].startTimeMs, original[3].endTimeMs) + original.drop(4)
        val text = (romaji.take(4) + "zutto soba ni" + romaji.drop(4)).joinToString("\n")
        assertEquals(romaji.zip(starts).toMap() + ("zutto soba ni" to starts[3]), timesOf(parsePhoneticTimeline(text, duet)))
    }

    @Test
    fun `section names take no line and counting aloud is part of the song`() {
        for (count in listOf("(1,2,3,4)", "(1,000)", "(123, 123)")) {
            val text = "[Verse 1]\n$count\n${romaji[0]}\n[Chorus: Singer]\n${romaji[1]}"
            val counted = listOf(LyricEntry("1 2 3 4", 0L, 400L)) + original.take(2)
            assertEquals(mapOf(count to 0L, romaji[0] to starts[0], romaji[1] to starts[1]), timesOf(parsePhoneticTimeline(text, counted)))
        }
    }

    @Test
    fun `lyrics written in brackets are kept`() {
        val lines = parsePhoneticTimeline("[${romaji[0]}]\n(${romaji[1]})", original.take(2))
        assertEquals(mapOf("[${romaji[0]}]" to starts[0], "(${romaji[1]})" to starts[1]), timesOf(lines))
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
            "\uFEFFDialogue: 0,0:00:00.50,0:00:04.00,Default,,0,0,0,,aoi sora", "[00:01.00]\n[00:02.00]",
            "[500, 3000]<0,300,0>aoi", "[00: 01.00]aoi sora", "(00:01.00)aoi sora", "{100}{140}aoi sora",
            "aoi(0,80)sora(80,90)", "[1000,900]<0,300,-1>aoi<300,500,-1>sora", "{\\k40}aoi {\\k50}sora", "aoi(500,300)sora(800,200)", "aoi sora\n<p begin=\"1s\" end=\"3s\">aoi</p>",
            "<Lyric_1 LyricContent=\"[500,3000]aoi(500,300)\"/>"
        )) assertTrue(text, parsePhoneticTimeline(text, original).isEmpty())
    }

    @Test
    fun `nothing is made up without text or without an original`() {
        assertTrue(parsePhoneticTimeline("", original).isEmpty())
        assertTrue(parsePhoneticTimeline("aoi sora", emptyList()).isEmpty())
        assertTrue(parsePhoneticTimeline("aoi sora", listOf(LyricEntry(" ", 0L, 1L))).isEmpty())
    }

    @Test(timeout = 20_000)
    fun `a file full of blank lines is read quickly`() {
        val lines = parsePhoneticTimeline(romaji[0] + "\n".repeat(200_000) + romaji[1], original)
        assertEquals(romaji.zip(starts).take(2).toMap(), timesOf(lines))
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

    @Test
    fun `a title above lines of a single kanji does not shift them`() {
        assertEquals(mapOf("kokoro" to "心", "hikari" to "光", "kaze" to "風", "yume" to "夢", "mata ne" to "またね"),
            pairs(listOf("夜空", "心", "光", "風", "夢", "またね"), "kokoro", "hikari", "kaze", "yume", "mata ne"))
    }

    @Test
    fun `a line in another language does not change how the rest is read`() {
        val korean = listOf("하늘", "오늘", "우리", "함께", "어디에", "괜찮아", "ありがとう")
        val expected = mapOf("oneul" to "오늘", "uri" to "우리", "hamkke" to "함께", "eodie" to "어디에", "gwaenchana" to "괜찮아", "arigatou" to "ありがとう")
        assertEquals(expected, pairs(korean, *expected.keys.toTypedArray()))
    }

    @Test
    fun `syllables joined by their vowels are told apart`() {
        assertEquals(mapOf("maeum" to "마음", "uri" to "우리"), pairs(listOf("서울", "마음", "우리"), "maeum", "uri"))
        assertEquals(mapOf("gōnglüè" to "攻略", "huíjiā" to "回家", "míngtiānjiàn" to "明天见"),
            pairs(listOf("在一起", "攻略", "回家", "明天见"), "gōnglüè", "huíjiā", "míngtiānjiàn"))
        assertEquals(mapOf("wǒ xiǎng nǐ" to "我想你", "wǒ ài nǐ" to "我爱你", "yīng xióng" to "英雄", "zài jiàn" to "再见"),
            pairs(listOf("曾经的你", "我想你", "我爱你", "英雄", "再见"), "wǒ xiǎng nǐ", "wǒ ài nǐ", "yīng xióng", "zài jiàn"))
    }

    @Test
    fun `translated lines and lines sung together can be in one song`() {
        val lines = listOf("きみ" to 1L, "你" to 1L, "さよなら" to 4L, "そら" to 4L, "夢" to 7L, "あした" to 10L)
            .map { (text, second) -> LyricEntry(text, second * 1_000L, second * 1_000L + 2_000L) }
        assertEquals(mapOf("kimi" to 1_000L, "sayonara" to 4_000L, "sora" to 4_000L, "yume" to 7_000L, "ashita" to 10_000L),
            timesOf(parsePhoneticTimeline("kimi\nsayonara\nsora\nyume\nashita", lines)))
    }

    @Test
    fun `the line number tells apart lines that start together`() {
        val lines = listOf("你" to 1L, "きみ" to 1L, "さよなら" to 4L, "そら" to 4L, "夢" to 7L)
            .map { (text, second) -> LyricEntry(text, second * 1_000L, second * 1_000L + 2_000L) }
        assertEquals(listOf(1 to "kimi", 2 to "sayonara", 4 to "yume"), pairPlainPhonetic("kimi\nsayonara\n//\nyume", lines))
        assertTrue(pairPlainPhonetic("[00:01.00]kimi", lines).isEmpty())
    }

    @Test
    fun `a mark for an empty line keeps its place`() {
        val poem = listOf("春眠不觉晓", "处处闻啼鸟", "夜来风雨声", "花落知多少")
        assertEquals(mapOf("chù chù wén tí niǎo" to poem[1], "yè lái fēng yǔ shēng" to poem[2], "huā luò zhī duō shǎo" to poem[3]),
            pairs(poem, "//", "chù chù wén tí niǎo", "yè lái fēng yǔ shēng", "huā luò zhī duō shǎo"))
    }

    @Test
    fun `two marks far apart do not shift the lines of equal length between them`() {
        val sung = listOf("东临碣石" to "dong lin jie shi", "以观沧海" to "yi guan cang hai", "水何澹澹" to "shui he dan dan", "山岛竦峙" to "shan dao song zhi",
            "树木丛生" to "shu mu cong sheng", "百草丰茂" to "bai cao feng mao", "秋风萧瑟" to "qiu feng xiao se", "洪波涌起" to "hong bo yong qi",
            "日月之行" to "ri yue zhi xing", "若出其中" to "ruo chu qi zhong", "星汉灿烂" to "xing han can lan", "若出其里" to "ruo chu qi li",
            "幸甚至哉" to "xing shen zhi zai", "歌以咏志" to "ge yi yong zhi")
        val expected = sung.associate { (text, reading) -> reading to text }
        assertEquals(expected, pairs(listOf("啦啦啦啦") + expected.values + "啦啦啦啦", "//", *expected.keys.toTypedArray(), "//"))
    }

    @Test
    fun `marks do not make a well matched song fall back to its order`() {
        val sung = listOf("きみのこえ" to "kimi no koe", "ここにいる" to "koko ni iru", "そらをみて" to "sora wo mite", "あいたいよ" to "aitai yo",
            "はしりだす" to "hashiridasu", "どこまでも" to "doko made mo")
        val expected = sung.associate { (text, reading) -> reading to text }
        assertEquals(expected, pairs(listOf("青空") + expected.values + "Stay with me, take my hand", *expected.keys.toTypedArray(), "//", "//"))
    }

    @Test
    fun `a korean translation of a japanese song does not shift it whichever line comes first`() {
        val song = listOf("もういちど" to "다시 한번", "あいたいよ" to "보고 싶어", "ここにいて" to "여기 있어 줘", "わすれない" to "잊지 않을게")
        val romaji = listOf("mou ichido", "aitai yo", "koko ni ite", "wasurenai")
        for (swapped in listOf(false, true)) {
            val lines = listOf(LyricEntry("約束", 0L, 4_000L)) + song.flatMapIndexed { index, (japanese, korean) ->
                val start = (index + 1) * 4_000L
                listOf(LyricEntry(japanese, start, start + 4_000L), LyricEntry(korean, start, start + 4_000L)).let { if (swapped) it.reversed() else it }
            }
            assertEquals("swapped $swapped", romaji.mapIndexed { index, text -> text to (index + 1) * 4_000L }.toMap(),
                timesOf(parsePhoneticTimeline(romaji.joinToString("\n"), lines)))
        }
    }

    @Test
    fun `english lines sung together in a translated song are both kept`() {
        val lines = listOf("きみ" to 1L, "你" to 1L, "Goodbye" to 4L, "Save me" to 4L, "Take me" to 7L, "あした" to 10L)
            .map { (text, second) -> LyricEntry(text, second * 1_000L, second * 1_000L + 2_000L) }
        assertEquals(mapOf("kimi" to 1_000L, "Goodbye" to 4_000L, "Save me" to 4_000L, "Take me" to 7_000L, "ashita" to 10_000L),
            timesOf(parsePhoneticTimeline("kimi\nGoodbye\nSave me\nTake me\nashita", lines)))
    }

    @Test
    fun `a file header does not hide that the lines have their own times`() {
        for (body in listOf("[500,3000]<0,300,0>sakura\n[4000,3000]<0,300,0>sora", "(00:01)sakura\n(00:04)sora",
            "[1000,900]<0,900,0>sakura\n[2000,500]", "[500,1200]<0,600,0>1<600,600,0>2\n[4000,900]<0,900,0>sora")) {
            assertTrue(body, parsePhoneticTimeline("[ti:Sakura]\n[ar:Yuki]\n[ver:v1.0]\n[Verse 1]\n$body\n[Chorus]", original).isEmpty())
        }
    }

    @Test
    fun `lines marked with the singer and repeated counting are kept`() {
        assertEquals(mapOf("[A: kimi]" to "きみ", "[B: ashita]" to "あした"), pairs(listOf("きみ", "あした"), "[A: kimi]", "[B: ashita]"))
        val counted = listOf(LyricEntry("1 2 3 4", 0L, 200L), LyricEntry("1 2 3 4", 200L, 400L)) + original
        for (count in listOf("(1,2,3,4)", "(1,2,3,4) Hey!")) {
            assertEquals(listOf(count, count, romaji[0]), parsePhoneticTimeline("$count\n$count\n${romaji[0]}", counted).map { it.text })
        }
    }

    @Test
    fun `marks for empty lines are no romanization`() {
        for (text in listOf("//\n//", "／／\n/ /")) {
            assertTrue(parsePhoneticTimeline(text, original).isEmpty())
            assertTrue(!isPlainPhonetic(text))
        }
    }

    @Test(timeout = 10_000)
    fun `many short lines at the time of a very long one are read quickly`() {
        val lines = listOf(LyricEntry("a".repeat(100_000), 0L, 0L)) + List(20_000) { LyricEntry("b", 0L, 0L) } +
            LyricEntry("きみ", 3_000L, 4_000L)
        assertEquals(1, parsePhoneticTimeline("kimi", lines).size)
    }
}
