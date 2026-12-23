package moe.ouom.neriplayer.lyrics.script

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.lyrics.parser.isLyricCreditMetadataLine
import moe.ouom.neriplayer.lyrics.parser.isLyricCreditOrNoticeLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ChineseScriptConverterTest {
    private val simplified = ChineseScript.SIMPLIFIED.converter
    private val taiwan = ChineseScript.TAIWAN.converter
    private val hongKong = ChineseScript.HONG_KONG.converter

    private fun ChineseScriptConverter.read(vararg lines: String): List<String> =
        lines.map(checkNotNull(forLyrics(lines.toList())))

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
        assertNull(taiwan.forLyrics(listOf("皇后說的話", "公里外的你", "看著我")))
        assertNull(hongKong.forLyrics(listOf("皇后說的話", "群裡的人")))
        assertNull(simplified.forLyrics(listOf("皇后说的话", "著名的你", "乾坤")))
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
        val japanese = listOf("時間が流れて", "運命", "愛してる", "君の声が", "会いたい")
        assertNull(simplified.forLyrics(japanese))
        assertNull(taiwan.forLyrics(japanese + "未来"))
        assertEquals(listOf("사랑해 愛", "我爱你", "I love you"), simplified.read("사랑해 愛", "我愛你", "I love you"))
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
        assertEquals(listOf("時間が流れて\n时间流逝", "愛してる\n我爱你"), simplified.read("時間が流れて\n時間流逝", "愛してる\n我愛你"))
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
    fun `every word in the tables comes out as listed`() {
        listOf("to-simplified.txt" to simplified, "to-traditional.txt" to hongKong).forEach { (file, converter) ->
            val blocks = checkNotNull(javaClass.getResourceAsStream("/chinese-script/$file")).bufferedReader().readText().split("\n\n")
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
