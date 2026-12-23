package moe.ouom.neriplayer.lyrics.script

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.lyrics.parser.isLyricCreditMetadataLine
import moe.ouom.neriplayer.lyrics.parser.isLyricCreditOrNoticeLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChineseScriptConverterTest {
    private val simplified = ChineseScript.SIMPLIFIED.converter
    private val taiwan = ChineseScript.TAIWAN.converter
    private val hongKong = ChineseScript.HONG_KONG.converter

    private fun lyricsOf(vararg texts: String) =
        texts.mapIndexed { index, text -> LyricEntry(text, index * 1_000L, (index + 1) * 1_000L) }

    private fun ChineseScriptConverter.read(vararg texts: String): List<String> = convert(lyricsOf(*texts)).map { it.text }

    private fun assertLeftAlone(converter: ChineseScriptConverter, vararg texts: String) {
        val lyrics = lyricsOf(*texts)
        assertSame(lyrics, converter.convert(lyrics))
    }

    private fun moment(start: Long, vararg lines: String) = lines.map { LyricEntry(it, start, start + 1_000L) }

    @Test
    fun `lyrics from Taiwan and Hong Kong read naturally in simplified`() {
        assertEquals(
            listOf("我爱你，看着你的头发", "你讲什么", "看着你", "著名的原著", "乾坤里干杯", "作词：林夕"),
            simplified.read("我愛妳，看著妳的頭髮", "你講甚麼", "看著妳", "著名的原著", "乾坤裡乾杯", "作詞：林夕")
        )
        assertEquals(
            listOf("沉默着昏昏沉沉", "沈从文", "借着酒意", "慰藉着谁", "背着行囊"),
            simplified.read("沈默著昏昏沈沈", "沈從文", "藉著酒意", "慰藉著誰", "揹著行囊")
        )
    }

    @Test
    fun `simplified lyrics get the traditional character that fits the word`() {
        assertEquals(
            listOf("以後的心裡話", "皇后的頭髮", "看著你", "我只有一隻貓", "幾公里外的鐘聲", "說不出口的愛"),
            taiwan.read("以后的心里话", "皇后的头发", "看着你", "我只有一只猫", "几公里外的钟声", "说不出口的爱")
        )
        assertEquals(listOf("以後的心裏話", "看着你", "説給你聽", "台上的燈"), hongKong.read("以后的心里话", "看着你", "说给你听", "台上的灯"))
    }

    @Test
    fun `lyrics already written for the reader are left alone`() {
        assertLeftAlone(taiwan, "皇后說的話", "公里外的你", "看著我")
        assertLeftAlone(hongKong, "皇后說的話", "群裡的人")
        assertLeftAlone(simplified, "皇后说的话", "著名的你", "乾坤")
    }

    @Test
    fun `stray lines in the other script are converted without touching the rest`() {
        assertEquals(
            listOf("皇后說的話", "公里外的你", "愛是一種奇妙的東西"),
            taiwan.read("皇后說的話", "公里外的你", "爱是一种奇妙的东西")
        )
        assertEquals(listOf("这是我们的爱", "爱是一种奇妙的东西"), simplified.read("这是我们的爱", "愛是一種奇妙的東西"))
    }

    @Test
    fun `Japanese and Korean keep their own characters`() {
        val japanese = arrayOf("時間が流れて", "運命", "愛してる", "君の声が", "会いたい")
        assertLeftAlone(simplified, *japanese)
        assertLeftAlone(taiwan, *japanese, "未来")
        assertEquals(listOf("사랑해 愛", "我爱你", "I love you"), simplified.read("사랑해 愛", "我愛你", "I love you"))
        assertLeftAlone(simplified, "사랑해", "運命", "愛", "보고 싶어")
    }

    @Test
    fun `a Japanese song with many kanji-only lines is not taken for Chinese`() {
        val kana = arrayOf("君の声が", "会いたい", "愛してる", "夢を見た")
        assertLeftAlone(simplified, "運命", "時間", "東京", *kana)
        assertLeftAlone(simplified, "運命", "時間", "東京", "無我夢中", "前時代的境界線", "君の声が", "会いたい")
        assertLeftAlone(taiwan, "未来", "世界", "恋愛", *kana)
        assertEquals(listOf("命运", "时间", "这是东京"), simplified.read("命運", "時間", "這是東京", *kana).take(3))
    }

    @Test
    fun `Taiwanese lyrics written with bopomofo are still Chinese`() {
        assertEquals(listOf("ㄟ 够啰", "别ㄍㄧㄣ那么久"), simplified.read("ㄟ 夠囉", "別ㄍㄧㄣ那麼久"))
        assertEquals(listOf("別ㄍㄧㄣ那麼久", "等壓軸"), taiwan.read("别ㄍㄧㄣ那么久", "等压轴"))
    }

    @Test
    fun `Chinese written between or below Japanese lines is converted on its own`() {
        assertEquals(
            listOf("時間が流れて", "时间缓缓流逝", "愛してる", "我爱你"),
            simplified.read("時間が流れて", "時間緩緩流逝", "愛してる", "我愛你")
        )
        assertEquals(
            listOf("時間が流れて\n时间流逝", "運命\n命运", "愛してる\n我爱你"),
            simplified.read("時間が流れて\n時間流逝", "運命\n命運", "愛してる\n我愛你")
        )
    }

    @Test
    fun `a Japanese line in kanji only is told apart from the translation shown with it`() {
        val translationBelow = moment(0L, "時間が流れて", "時間流逝") + moment(1_000L, "運命", "命運") + moment(2_000L, "君の声が", "妳的聲音")
        assertEquals(
            listOf("時間が流れて", "时间流逝", "運命", "命运", "君の声が", "你的声音"),
            simplified.convert(translationBelow).map { it.text }
        )
        val translationAbove = moment(0L, "時間流逝", "時間が流れて") + moment(1_000L, "命運", "運命") + moment(2_000L, "妳的聲音", "君の声が")
        assertEquals(
            listOf("时间流逝", "時間が流れて", "命运", "運命", "你的声音", "君の声が"),
            simplified.convert(translationAbove).map { it.text }
        )
        val untranslated = moment(0L, "君の声が", "妳的聲音") + moment(1_000L, "運命")
        assertEquals(listOf("君の声が", "你的声音", "運命"), simplified.convert(untranslated).map { it.text })
        val credits = moment(0L, "作詞：林夕", "作曲：陳輝陽") + moment(1_000L, "我愛妳")
        assertEquals(listOf("作词：林夕", "作曲：陈辉阳", "我爱你"), simplified.convert(credits).map { it.text })
    }

    @Test
    fun `a translation is recognised by its place even without a character that only Chinese uses`() {
        assertEquals(
            listOf("時間が流れて", "时间流逝", "愛してる", "深爱着"),
            simplified.convert(moment(0L, "時間が流れて", "時間流逝") + moment(1_000L, "愛してる", "深愛著")).map { it.text }
        )
        assertEquals(listOf("時間が流れて\n时间流逝", "愛してる\n深爱着"), simplified.read("時間が流れて\n時間流逝", "愛してる\n深愛著"))
        val backingVocals = moment(0L, "君の声が", "運命") + moment(1_000L, "会いたい") + moment(2_000L, "愛してる") + moment(3_000L, "夢を見た")
        assertSame(backingVocals, simplified.convert(backingVocals))
    }

    @Test
    fun `lines that can only be Chinese are converted however few they are`() {
        val repeated = moment(0L, "愛してる", "我愛你") + moment(1_000L, "君を愛してる", "我愛你") + moment(2_000L, "世界")
        assertEquals(listOf("愛してる", "我爱你", "君を愛してる", "我爱你", "世界"), simplified.convert(repeated).map { it.text })

        val untranslated = arrayOf("君の声が", "会いたい", "夢を見た", "運命", "ありがとう")
        val partly = moment(0L, "時間が流れて", "時間流逝") + moment(1L, "愛してる", "我愛你") + lyricsOf(*untranslated)
        assertEquals(
            listOf("時間が流れて", "时间流逝", "愛してる", "我爱你", *untranslated),
            simplified.convert(partly).map { it.text }
        )
        assertEquals(listOf(*untranslated, "我爱你"), simplified.read(*untranslated, "我愛你"))
    }

    @Test
    fun `a Chinese song with a few translated Japanese lines is converted as a whole`() {
        val lyrics = moment(0L, "我們的愛") + moment(1_000L, "愛してる", "深愛著") + moment(2_000L, "這樣的夜", "以後的夜")
        assertEquals(
            listOf("我们的爱", "愛してる", "深爱着", "这样的夜", "以后的夜"),
            simplified.convert(lyrics).map { it.text }
        )
        assertEquals(listOf("我們的愛\n以後"), taiwan.read("我们的爱\n以后"))
    }

    @Test
    fun `a Japanese line in kanji only has no say in how its translation is written`() {
        assertEquals(
            listOf("ありがとう", "我們", "愛情", "以後"),
            taiwan.convert(moment(0L, "ありがとう", "我们") + moment(1_000L, "愛情", "以后")).map { it.text }
        )
    }

    @Test
    fun `word timings stay on the same characters`() {
        val words = listOf(WordTiming(0L, 300L, 1), WordTiming(300L, 600L, 2), WordTiming(600L, 900L, 1))
        val entry = LyricEntry("你的头发", 0L, 900L, words)
        assertEquals(listOf(entry.copy(text = "你的頭髮")), taiwan.convert(listOf(entry)))
    }

    @Test
    fun `a translation is judged apart from the lyrics it belongs to`() {
        val lyrics = listOf(
            LyricEntry("時間が流れて", 0L, 1_000L, translation = "時間緩緩流逝"),
            LyricEntry("運命", 1_000L, 2_000L, translation = "命運"),
            LyricEntry("君の声が", 2_000L, 3_000L)
        )
        assertEquals(
            listOf(lyrics[0].copy(translation = "时间缓缓流逝"), lyrics[1].copy(translation = "命运"), lyrics[2]),
            simplified.convert(lyrics)
        )
    }

    @Test
    fun `lyrics that need no change are returned as they are`() {
        val lyrics = listOf(LyricEntry("I love you", 0L, 1_000L), LyricEntry("我爱你", 1_000L, 2_000L))
        assertSame(lyrics, simplified.convert(lyrics))
        assertEquals(emptyList<LyricEntry>(), simplified.convert(emptyList()))
    }

    @Test
    fun `credits are still recognised once the lyrics are traditional`() {
        val credits = listOf(
            "作词人", "编曲人", "贝司", "弦乐", "弦乐团", "企划群", "母带工程师", "制作公司"
        ).map { "$it：某某" } + listOf(
            "严禁翻唱", "不得转载", "禁止转载", "某某享有本翻译作品的著作权", "歌词翻译由某某提供", "歌词贡献者 某某", "翻译贡献者 某某"
        )
        listOf(taiwan, hongKong).forEach { converter ->
            credits.forEach { credit ->
                val shown = converter.read(credit, "我们说过的话").first()
                assertEquals(shown, isLyricCreditOrNoticeLine(credit), isLyricCreditOrNoticeLine(shown))
                assertEquals(shown, isLyricCreditMetadataLine(credit), isLyricCreditMetadataLine(shown))
            }
        }
    }

    @Test
    fun `words left half converted in the source dictionary are corrected`() {
        assertEquals(listOf("不可赀计"), simplified.read("不可貲計"))
        assertEquals(listOf("類別範本", "別走"), taiwan.read("类别范本", "别走"))
        assertEquals(listOf("別走"), hongKong.read("别走"))
    }

    @Test
    fun `tables checked out with Windows line breaks work the same`() {
        val table = ChineseScriptTable.parse(tableText("to-traditional.txt").replace("\n", "\r\n"), 3)
        assertEquals("以後的心裏話", table.convert("以后的心里话"))
        assertEquals("你的头发", ChineseScriptTable.parse(tableText("to-simplified.txt").replace("\n", "\r\n"), null).convert("妳的頭髮"))
    }

    private fun tableText(file: String): String =
        checkNotNull(javaClass.getResourceAsStream("/chinese-script/$file")).bufferedReader().readText().replace("\r\n", "\n")

    @Test
    fun `every word in the tables comes out as listed`() {
        listOf("to-simplified.txt" to simplified, "to-traditional.txt" to hongKong).forEach { (file, converter) ->
            val blocks = tableText(file).split("\n\n")
            val variants = blocks.getOrNull(3)?.trim()?.chunked(2)?.associate { it[0] to it[1] }.orEmpty()
            val phrases = blocks[1].split(' ', '\n').filter(String::isNotEmpty)
            val table = ChineseScriptTable.load(file, if (converter === simplified) null else 3)
            val wrong = phrases.filter { phrase ->
                val expected = phrase.drop(phrase.length / 2).map { variants[it] ?: it }.joinToString("")
                table.convert(phrase.take(phrase.length / 2)) != expected
            }
            assertEquals(emptyList<String>(), wrong)
        }
    }
}
