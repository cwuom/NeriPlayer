package moe.ouom.neriplayer.ui.component.lyrics

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.lyrics.parser.flattenWordTimedEntries
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.lyrics.parser.parseTtmlLyrics
import moe.ouom.neriplayer.lyrics.parser.resolveLyricsEditorInitialText
import moe.ouom.neriplayer.lyrics.parser.resolvePreferredLyricContent
import moe.ouom.neriplayer.lyrics.parser.toEditableLyricsText

import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.BlendMode

class AdvancedLyricsViewTest {
    @Test
    fun `initial placement starts on the first singing line or the next line in an interlude`() {
        val lines = List(300) { index -> SyncedLine("line $index", null, index * 1000, index * 1000 + 750) }
        assertEquals(0, initialAdvancedLyricIndex(emptyList(), 1_000, false))
        assertEquals(0, initialAdvancedLyricIndex(lines, 0, false))
        assertEquals(253, initialAdvancedLyricIndex(lines, 253_200, false))
        assertEquals(254, initialAdvancedLyricIndex(lines, 253_750, false))
        assertEquals(299, initialAdvancedLyricIndex(lines, Int.MAX_VALUE, false))
        assertEquals(0, initialAdvancedLyricIndex(lines, 253_200, true))
    }

    @Test
    fun `initial placement includes overlapping accompaniment and ends at its exclusive boundary`() {
        val main = buildAdvancedSyncedLyrics(
            null, null, listOf(LyricEntry("a", 1000, 1500, listOf(WordTiming(1000, 1500, 1)))), emptyList()
        ).lines.single() as KaraokeLine.MainKaraokeLine
        val backing = KaraokeLine.AccompanimentKaraokeLine(emptyList(), null, main.alignment, 1400, 2600)
        val lines = listOf(
            SyncedLine("first", null, 0, 500),
            main.copy(accompanimentLines = listOf(backing)),
            SyncedLine("next", null, 1800, 3000)
        )
        assertEquals(1, initialAdvancedLyricIndex(lines, 2400, false))
        assertEquals(2, initialAdvancedLyricIndex(lines, 2600, false))
    }

    @Test
    fun `timed text skips empty spans and clamps overflow without dropping the remaining characters`() {
        val entry = LyricEntry(
            text = "开场\uD834\uDD1E尾声",
            startTimeMs = 0,
            endTimeMs = 500,
            words = listOf(
                WordTiming(0, 100, 2),
                WordTiming(100, 200, -1),
                WordTiming(200, 300, 2),
                WordTiming(300, 250, Int.MAX_VALUE),
                WordTiming(400, 500, 1)
            )
        )
        val lyrics = buildAdvancedSyncedLyrics(null, null, listOf(entry), emptyList())
        val line = lyrics.lines.single() as KaraokeLine.MainKaraokeLine

        assertEquals(listOf("开场", "\uD834\uDD1E", "尾声"), line.syllables.map { it.content })
        assertEquals(listOf(0, 200, 300), line.syllables.map { it.start })
        assertEquals(listOf(100, 300, 300), line.syllables.map { it.end })
    }

    private val embeddedTranslationTtml = """
        <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
            <body><div>
                <p begin="00:00:01.000" end="00:00:03.000">
                    <span begin="00:00:01.000" end="00:00:03.000">first</span>
                    <span ttm:role="x-bg" begin="00:00:01.000" end="00:00:02.000">
                        <span begin="00:00:01.000" end="00:00:02.000">background</span>
                        <span ttm:role="x-translation">old accompaniment</span>
                    </span>
                    <span ttm:role="x-translation">old first</span>
                    <span ttm:role="x-roman">old phonetic</span>
                </p>
                <p begin="00:00:05.000" end="00:00:07.000">
                    <span begin="00:00:05.000" end="00:00:07.000">second</span>
                    <span ttm:role="x-translation">old second</span>
                </p>
            </div></body>
        </tt>
    """.trimIndent()

    @Test
    fun `explicit translation or phonetic clear removes embedded ttml and accompaniment translations`() {
        val legacy = buildAdvancedSyncedLyrics(embeddedTranslationTtml, null, emptyList(), emptyList())
        assertEquals("old first", (legacy.lines.first() as KaraokeLine.MainKaraokeLine).translation)
        assertEquals("old accompaniment", (legacy.lines.first() as KaraokeLine.MainKaraokeLine).accompanimentLines!!.single().translation)
        for (phonetic in listOf(false, true)) {
            val cleared = buildAdvancedSyncedLyrics(embeddedTranslationTtml, "", emptyList(), emptyList(), phonetic)
            assertEquals(2, cleared.lines.size)
            for (line in cleared.lines) {
                val karaoke = line as KaraokeLine.MainKaraokeLine
                assertEquals(null, karaoke.translation)
                karaoke.accompanimentLines.orEmpty().forEach { assertEquals(null, it.translation) }
            }
        }
    }

    @Test
    fun `sparse independent translation replaces embedded text and leaves unmatched lines untranslated`() {
        val result = buildAdvancedSyncedLyrics(embeddedTranslationTtml, "[00:01.00]new first", emptyList(), emptyList())
        val first = result.lines.first() as KaraokeLine.MainKaraokeLine
        assertEquals("new first", first.translation)
        assertEquals(null, first.accompanimentLines!!.single().translation)
        assertEquals(null, (result.lines.last() as KaraokeLine.MainKaraokeLine).translation)
        val plain = buildAdvancedSyncedLyrics(null, "", listOf(LyricEntry("original", 1000, 2000, translation = "old plain")), emptyList())
        assertEquals(null, (plain.lines.single() as SyncedLine).translation)
    }

    @Test
    fun `sparse external phonetics and missing embedded phonetics never display old translations as romanization`() {
        val sparse = buildAdvancedSyncedLyrics(embeddedTranslationTtml, null, emptyList(),
            listOf(LyricEntry("new phonetic", 1000, 3000)), showPhoneticAsTranslation = true)
        val first = sparse.lines.first() as KaraokeLine.MainKaraokeLine
        assertEquals("new phonetic", first.translation)
        assertEquals(null, first.accompanimentLines!!.single().translation)
        assertEquals(null, (sparse.lines.last() as KaraokeLine.MainKaraokeLine).translation)
        val embedded = buildAdvancedSyncedLyrics(embeddedTranslationTtml, null, emptyList(), emptyList(),
            showPhoneticAsTranslation = true)
        assertEquals("old phonetic", (embedded.lines.first() as KaraokeLine.MainKaraokeLine).translation)
        assertEquals(null, (embedded.lines.last() as KaraokeLine.MainKaraokeLine).translation)
    }

    @Test
    fun `preview can use source over blend on light surfaces`() {
        assertEquals(BlendMode.SrcOver, resolveAdvancedLyricsBlendMode(false))
        assertEquals(BlendMode.Plus, resolveAdvancedLyricsBlendMode(true))
    }

    @Test
    fun `buildAdvancedSyncedLyrics converts word timed entries into karaoke line`() {
        val lyrics = listOf(
            LyricEntry(
                text = "难以忘记",
                startTimeMs = 12_580L,
                endTimeMs = 16_050L,
                words = listOf(
                    WordTiming(startTimeMs = 12_580L, endTimeMs = 12_830L, charCount = 1),
                    WordTiming(startTimeMs = 12_830L, endTimeMs = 13_130L, charCount = 1),
                    WordTiming(startTimeMs = 13_130L, endTimeMs = 13_330L, charCount = 2)
                )
            )
        )

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = null,
            rawTranslatedLyrics = null,
            lyrics = lyrics,
            translatedLyrics = emptyList()
        )

        val line = result.lines.single() as KaraokeLine.MainKaraokeLine
        assertEquals(3, line.syllables.size)
        assertEquals("难", line.syllables[0].content)
        assertEquals("以", line.syllables[1].content)
        assertEquals("忘记", line.syllables[2].content)
    }

    @Test
    fun `buildAdvancedSyncedLyrics renders enhanced lrc on the full screen lyrics page`() {
        val rawLyrics = """
            [00:00.000] <00:00.000>夜<00:00.356>曲<00:00.712>
            """.trimIndent()
        val result = buildAdvancedSyncedLyrics(
            rawLyrics = rawLyrics,
            rawTranslatedLyrics = null,
            lyrics = parseNeteaseLyricsAuto(rawLyrics),
            translatedLyrics = emptyList()
        )

        val line = result.lines.single() as KaraokeLine.MainKaraokeLine
        assertEquals("夜曲", line.syllables.joinToString(separator = "") { it.content })
        assertEquals(0, line.syllables.first().start)
        assertEquals(356, line.syllables.first().end)
        assertEquals(712, line.syllables.last().end)
    }

    @Test
    fun `buildAdvancedSyncedLyrics renders square bracket word timing and translation`() {
        val rawLyrics = """
            [00:01.000]日[00:01.200]本[00:01.400]
            [00:01.000]translation
            """.trimIndent()
        val parsedLyrics = parseNeteaseLyricsAuto(rawLyrics)

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = rawLyrics,
            rawTranslatedLyrics = null,
            lyrics = parsedLyrics,
            translatedLyrics = emptyList()
        )

        val line = result.lines.single() as KaraokeLine.MainKaraokeLine
        assertEquals("日本", line.syllables.joinToString(separator = "") { it.content })
        assertEquals(1_000, line.syllables.first().start)
        assertEquals(1_400, line.syllables.last().end)
        assertEquals("translation", line.translation)
    }

    @Test
    fun `parseTtmlLyrics keeps inline translation on word timed lines`() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
                <body><div>
                    <p begin="00:00:01.000" end="00:00:02.000">
                        <span begin="00:00:01.000" end="00:00:01.500">今日は</span>
                        <span begin="00:00:01.500" end="00:00:02.000">晴れ</span>
                        <span ttm:role="x-translation">今天放晴</span>
                    </p>
                </div></body>
            </tt>
        """.trimIndent()

        val entry = parseNeteaseLyricsAuto(ttml).single()

        assertEquals("今日は晴れ", entry.text)
        assertEquals("今天放晴", entry.translation)
        assertEquals(1_000L, entry.startTimeMs)
        assertEquals(2_000L, entry.endTimeMs)
    }

    @Test
    fun `buildAdvancedSyncedLyrics preserves embedded ttml translation`() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
                <body><div>
                    <p begin="00:00:01.000" end="00:00:02.000">
                        <span begin="00:00:01.000" end="00:00:02.000">今日は</span>
                        <span ttm:role="x-translation">今天</span>
                    </p>
                </div></body>
            </tt>
        """.trimIndent()
        val parsed = parseNeteaseLyricsAuto(ttml)

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = ttml,
            rawTranslatedLyrics = null,
            lyrics = parsed,
            translatedLyrics = emptyList()
        )

        val line = result.lines.single() as KaraokeLine.MainKaraokeLine
        assertEquals("今天", line.translation)
    }

    @Test
    fun `buildAdvancedSyncedLyrics uses trimmed plain lrc timeline`() {
        val rawLyrics = """
            [03:58.12]もっと、ちゃんと言って
            [04:00.67]
            [04:01.30]vo/mix：Neri
            [04:02.03]吉他solo：热闹的蛋白酥
        """.trimIndent()
        val parsedLyrics = parseNeteaseLyricsAuto(rawLyrics)

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = rawLyrics,
            rawTranslatedLyrics = null,
            lyrics = parsedLyrics,
            translatedLyrics = emptyList()
        )

        assertEquals(1, result.lines.size)
        val line = result.lines.single() as SyncedLine
        assertEquals("もっと、ちゃんと言って", line.content)
        assertEquals(240_670, line.end)
    }

    @Test
    fun `buildAdvancedSyncedLyrics attaches translation by overlap`() {
        val lyrics = listOf(
            LyricEntry(
                text = "Starlight",
                startTimeMs = 1_000L,
                endTimeMs = 2_000L
            )
        )
        val translations = listOf(
            LyricEntry(
                text = "星光",
                startTimeMs = 1_100L,
                endTimeMs = 1_900L
            )
        )

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = null,
            rawTranslatedLyrics = null,
            lyrics = lyrics,
            translatedLyrics = translations
        )

        val line = result.lines.single()
        assertTrue(line is SyncedLine)
        assertEquals("星光", (line as SyncedLine).translation)
    }

    @Test
    fun `buildAdvancedSyncedLyrics keeps raw translated lrc aligned on shared boundary`() {
        val lyrics = listOf(
            LyricEntry(
                text = "We've got all weekend",
                startTimeMs = 18_090L,
                endTimeMs = 22_620L
            ),
            LyricEntry(
                text = "Tear it up, tear it down",
                startTimeMs = 22_620L,
                endTimeMs = 24_630L
            )
        )

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = null,
            rawTranslatedLyrics = """
                [00:18.09]我们有一整个周末
                [00:22.62]撕碎它
            """.trimIndent(),
            lyrics = lyrics,
            translatedLyrics = emptyList()
        )

        val firstLine = result.lines[0] as SyncedLine
        val secondLine = result.lines[1] as SyncedLine
        assertEquals("我们有一整个周末", firstLine.translation)
        assertEquals("撕碎它", secondLine.translation)
    }

    @Test
    fun `buildAdvancedSyncedLyrics keeps sparse translation bound to its own line`() {
        val lyrics = listOf(
            LyricEntry(
                text = "My Baby",
                startTimeMs = 29_440L,
                endTimeMs = 30_180L
            ),
            LyricEntry(
                text = "Let It Go",
                startTimeMs = 30_180L,
                endTimeMs = 30_860L
            ),
            LyricEntry(
                text = "我们去过的每个角落像寄托",
                startTimeMs = 30_860L,
                endTimeMs = 32_780L
            ),
            LyricEntry(
                text = "那我们也笑过",
                startTimeMs = 32_780L,
                endTimeMs = 33_950L
            ),
            LyricEntry(
                text = "那逝去的生活的每个片段叫我如何删减",
                startTimeMs = 33_950L,
                endTimeMs = 37_080L
            )
        )

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = null,
            rawTranslatedLyrics = """
                [00:29.44]我的宝贝
                [00:30.18]放手吧
            """.trimIndent(),
            lyrics = lyrics,
            translatedLyrics = emptyList()
        )

        val firstLine = result.lines[0] as SyncedLine
        val secondLine = result.lines[1] as SyncedLine
        val thirdLine = result.lines[2] as SyncedLine
        val fourthLine = result.lines[3] as SyncedLine
        val fifthLine = result.lines[4] as SyncedLine
        assertEquals("我的宝贝", firstLine.translation)
        assertEquals("放手吧", secondLine.translation)
        assertEquals(null, thirdLine.translation)
        assertEquals(null, fourthLine.translation)
        assertEquals(null, fifthLine.translation)
    }

    @Test
    fun `buildAdvancedSyncedLyrics routes shared timestamp translation to the real lyric line`() {
        // 元数据行与正文行共享 15638ms, 翻译必须落在正文行而不是错位到元数据行
        val lyrics = listOf(
            LyricEntry(text = "出品：网易飓风", startTimeMs = 15_638L, endTimeMs = 15_638L),
            LyricEntry(text = "营销：网易飓风", startTimeMs = 15_638L, endTimeMs = 15_638L),
            LyricEntry(text = "OP：唯迹文化", startTimeMs = 15_638L, endTimeMs = 15_638L),
            LyricEntry(text = "爱上了一个人眼睛不说谎", startTimeMs = 15_638L, endTimeMs = 18_891L),
            LyricEntry(text = "眼泪总偷偷的躲在眼眶", startTimeMs = 18_891L, endTimeMs = 22_000L)
        )

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = null,
            rawTranslatedLyrics = """
                [00:15.638]爱上了译
                [00:18.891]眼泪译
            """.trimIndent(),
            lyrics = lyrics,
            translatedLyrics = emptyList()
        )

        assertEquals(null, (result.lines[0] as SyncedLine).translation)
        assertEquals(null, (result.lines[1] as SyncedLine).translation)
        assertEquals(null, (result.lines[2] as SyncedLine).translation)
        assertEquals("爱上了译", (result.lines[3] as SyncedLine).translation)
        assertEquals("眼泪译", (result.lines[4] as SyncedLine).translation)
    }

    @Test
    fun `buildAdvancedSyncedLyrics preserves metadata identity for exact translation preference`() {
        val result = buildAdvancedSyncedLyrics(
            rawLyrics = """
                [00:00.000]第一句[00:01.000]
                [00:04.000]OP：唯迹文化
                [00:04.000]正文[00:05.000]
                [00:08.000]下一句[00:09.000]
            """.trimIndent(),
            rawTranslatedLyrics = """
                [00:02.200]迟到一[00:03.000]
                [00:02.300]迟到二[00:03.100]
                [00:04.000]正文译[00:05.000]
                [00:08.000]下一句译[00:09.000]
            """.trimIndent(),
            lyrics = emptyList(),
            translatedLyrics = emptyList()
        )

        assertEquals(4, result.lines.size)
        assertEquals(null, (result.lines[1] as SyncedLine).translation)
        assertEquals("正文译", (result.lines[2] as SyncedLine).translation)
        assertEquals("下一句译", (result.lines[3] as SyncedLine).translation)
    }

    @Test
    fun `buildAdvancedSyncedLyrics shows no translation when translated lyric is metadata only`() {
        // Bug B: 翻译内容只有制作信息时不应显示任何翻译
        val lyrics = listOf(
            LyricEntry(text = "第一句", startTimeMs = 1_000L, endTimeMs = 2_000L),
            LyricEntry(text = "第二句", startTimeMs = 2_000L, endTimeMs = 3_000L)
        )

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = null,
            rawTranslatedLyrics = """
                [00:00.00]作词 : 罗言
                [00:01.00]作曲 : 罗言
            """.trimIndent(),
            lyrics = lyrics,
            translatedLyrics = emptyList()
        )

        assertEquals(null, (result.lines[0] as SyncedLine).translation)
        assertEquals(null, (result.lines[1] as SyncedLine).translation)
    }

    @Test
    fun `buildAdvancedSyncedLyrics drops credit lines from raw yrc`() {
        val rawYrc = """
            [0,1000](0,1000,0)作词：某某
            [1000,1000](1000,1000,0)制作人 Producer：某某
            [12580,3470](12580,250,0)难(12830,300,0)以
        """.trimIndent()

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = rawYrc,
            rawTranslatedLyrics = null,
            lyrics = parseNeteaseLyricsAuto(rawYrc),
            translatedLyrics = emptyList()
        )

        val line = result.lines.single() as KaraokeLine.MainKaraokeLine
        assertEquals("难以", line.syllables.joinToString(separator = "") { it.content })
    }

    @Test
    fun `buildAdvancedSyncedLyrics keeps parsed word timings when raw lyric is plain lrc`() {
        val lyrics = listOf(
            LyricEntry(
                text = "难以忘记",
                startTimeMs = 12_580L,
                endTimeMs = 16_050L,
                words = listOf(
                    WordTiming(startTimeMs = 12_580L, endTimeMs = 12_830L, charCount = 1),
                    WordTiming(startTimeMs = 12_830L, endTimeMs = 13_130L, charCount = 1),
                    WordTiming(startTimeMs = 13_130L, endTimeMs = 13_330L, charCount = 2)
                )
            )
        )

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = "[00:12.58]难以忘记",
            rawTranslatedLyrics = null,
            lyrics = lyrics,
            translatedLyrics = emptyList()
        )

        val line = result.lines.single() as KaraokeLine.MainKaraokeLine
        assertEquals(3, line.syllables.size)
    }

    @Test
    fun `buildPhoneticLyricEntries extracts line phonetic from raw ttml`() {
        val rawLyrics = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
                <body>
                    <div>
                        <p begin="00:01.000" end="00:02.000">
                            <span begin="00:01.000" end="00:01.500">Hello</span>
                            <span begin="00:01.500" end="00:02.000">World</span>
                            <span ttm:role="x-roman">Halo Waludo</span>
                        </p>
                    </div>
                </body>
            </tt>
        """.trimIndent()

        val result = buildPhoneticLyricEntries(
            rawLyrics = rawLyrics,
            lyrics = emptyList()
        )

        assertEquals("Halo Waludo", result.single().text)
        assertEquals(1_000L, result.single().startTimeMs)
    }

    @Test
    fun `buildAdvancedSyncedLyrics can display phonetic instead of translation`() {
        val rawLyrics = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
                <body>
                    <div>
                        <p begin="00:01.000" end="00:02.000">
                            <span begin="00:01.000" end="00:01.500">Hello</span>
                            <span begin="00:01.500" end="00:02.000">World</span>
                            <span ttm:role="x-translation">你好世界</span>
                            <span ttm:role="x-roman">Halo Waludo</span>
                        </p>
                    </div>
                </body>
            </tt>
        """.trimIndent()

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = rawLyrics,
            rawTranslatedLyrics = null,
            lyrics = emptyList(),
            translatedLyrics = emptyList(),
            showPhoneticAsTranslation = true
        )

        val line = result.lines.single() as KaraokeLine.MainKaraokeLine
        assertEquals("Halo Waludo", line.translation)
    }

    @Test
    fun `buildAdvancedSyncedLyrics uses external romanized lyrics as phonetic translation`() {
        val rawLyrics = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
                <body>
                    <div>
                        <p begin="00:01.000" end="00:02.000">
                            <span begin="00:01.000" end="00:01.500">今日は</span>
                            <span ttm:role="x-translation">今天</span>
                        </p>
                    </div>
                </body>
            </tt>
        """.trimIndent()
        val romanizedLyrics = listOf(
            LyricEntry(
                text = "kyo u wa",
                startTimeMs = 1_000L,
                endTimeMs = 2_000L
            )
        )

        val result = buildAdvancedSyncedLyrics(
            rawLyrics = rawLyrics,
            rawTranslatedLyrics = null,
            lyrics = emptyList(),
            translatedLyrics = romanizedLyrics,
            showPhoneticAsTranslation = true
        )

        val line = result.lines.single() as KaraokeLine.MainKaraokeLine
        assertEquals("kyo u wa", line.translation)
    }

    @Test
    fun `flattenWordTimedEntries removes word timings for plain lyric rendering`() {
        val flattened = listOf(
            LyricEntry(
                text = "难以忘记",
                startTimeMs = 12_580L,
                endTimeMs = 16_050L,
                words = listOf(
                    WordTiming(startTimeMs = 12_580L, endTimeMs = 12_830L, charCount = 1)
                )
            )
        ).flattenWordTimedEntries()

        assertFalse(flattened.single().words != null)
        assertEquals("难以忘记", flattened.single().text)
    }

    @Test
    fun `resolvePreferredLyricContent keeps stored lyric as source of truth`() {
        val preferred = resolvePreferredLyricContent(
            matchedLyric = "[00:12.58]难以忘记",
            preferredNeteaseLyric = "[12580,3470](12580,250,0)难(12830,300,0)以(13130,200,0)忘记"
        )

        assertEquals(
            "[00:12.58]难以忘记",
            preferred
        )
    }

    @Test
    fun `resolvePreferredLyricContent keeps explicit cleared lyric over fallback`() {
        val preferred = resolvePreferredLyricContent(
            matchedLyric = "",
            preferredNeteaseLyric = "[12580,3470](12580,250,0)难(12830,300,0)以(13130,200,0)忘记"
        )

        assertEquals("", preferred)
    }

    @Test
    fun `resolveLyricsEditorInitialText keeps explicit cleared lyric over displayed fallback`() {
        val resolved = resolveLyricsEditorInitialText(
            matchedLyric = "",
            preferredNeteaseLyric = "[12580,3470](12580,250,0)难(12830,300,0)以(13130,200,0)忘记",
            displayedLyricsText = "[00:12.58]旧歌词",
            displayedHasWordTimedEntries = true,
            fallbackLyricsText = "[00:12.58]远端旧歌词"
        )

        assertEquals("", resolved)
    }

    @Test
    fun `toEditableLyricsText preserves word timed entries as yrc`() {
        val serialized = listOf(
            LyricEntry(
                text = "难以忘记",
                startTimeMs = 12_580L,
                endTimeMs = 16_050L,
                words = listOf(
                    WordTiming(startTimeMs = 12_580L, endTimeMs = 12_830L, charCount = 1),
                    WordTiming(startTimeMs = 12_830L, endTimeMs = 13_130L, charCount = 1),
                    WordTiming(startTimeMs = 13_130L, endTimeMs = 13_330L, charCount = 2)
                )
            )
        ).toEditableLyricsText()

        assertEquals(
            "[12580,3470](12580,250,0)难(12830,300,0)以(13130,200,0)忘记",
            serialized
        )
    }

    @Test
    fun `shouldSnapInterpolatedPlaybackPosition only snaps on larger desync`() {
        assertTrue(
            shouldSnapInterpolatedPlaybackPosition(
                externalPositionMs = 3_000L,
                renderedPositionMs = 2_700L,
                isPlaying = true
            )
        )
        assertTrue(
            shouldSnapInterpolatedPlaybackPosition(
                externalPositionMs = 3_000L,
                renderedPositionMs = 3_000L,
                isPlaying = false
            )
        )
    }

    @Test
    fun `resolveInterpolatedPlaybackPosition keeps tiny backward drift from causing visible jump`() {
        val predicted = resolveInterpolatedPlaybackPosition(
            anchorPositionMs = 1_000L,
            anchorRealtimeNanos = 1_000_000_000L,
            frameRealtimeNanos = 1_078_000_000L,
            playbackSpeed = 1f,
            previousRenderedPositionMs = 1_080L
        )

        assertEquals(1_080L, predicted)
    }

    @Test
    fun `resolveAnchoredInterpolatedPlaybackPosition keeps local render ahead within tolerance`() {
        val resolved = resolveAnchoredInterpolatedPlaybackPosition(
            externalPositionMs = 1_000L,
            renderedPositionMs = 1_120L,
            isPlaying = true
        )

        assertEquals(1_120L, resolved)
    }

    @Test
    fun `anchored interpolation continues forward after stale external position`() {
        val resolved = resolveAnchoredInterpolatedPlaybackPosition(
            externalPositionMs = 1_000L,
            renderedPositionMs = 1_120L,
            isPlaying = true
        )
        val nextFramePosition = resolveInterpolatedPlaybackPosition(
            anchorPositionMs = resolved,
            anchorRealtimeNanos = 1_000_000_000L,
            frameRealtimeNanos = 1_033_000_000L,
            playbackSpeed = 1f,
            previousRenderedPositionMs = resolved
        )

        assertEquals(1_153L, nextFramePosition)
    }

    @Test
    fun `resolveInterpolatedPlaybackPosition keeps continuous interpolation during long frame stalls`() {
        val predicted = resolveInterpolatedPlaybackPosition(
            anchorPositionMs = 5_000L,
            anchorRealtimeNanos = 1_000_000_000L,
            frameRealtimeNanos = 1_600_000_000L,
            playbackSpeed = 1f,
            previousRenderedPositionMs = 5_000L
        )

        assertEquals(5_600L, predicted)
    }

    @Test
    fun `shouldRenderInterpolatedPlaybackFrame respects default frame interval`() {
        assertTrue(
            shouldRenderInterpolatedPlaybackFrame(
                lastRenderedFrameNanos = 0L,
                frameNanos = 1_000_000_000L,
                frameIntervalNanos = InterpolatedPlaybackDefaultFrameIntervalNanos
            )
        )
        assertFalse(
            shouldRenderInterpolatedPlaybackFrame(
                lastRenderedFrameNanos = 1_000_000_000L,
                frameNanos = 1_020_000_000L,
                frameIntervalNanos = InterpolatedPlaybackDefaultFrameIntervalNanos
            )
        )
        assertTrue(
            shouldRenderInterpolatedPlaybackFrame(
                lastRenderedFrameNanos = 1_000_000_000L,
                frameNanos = 1_034_000_000L,
                frameIntervalNanos = InterpolatedPlaybackDefaultFrameIntervalNanos
            )
        )
    }

    @Test
    fun `shouldRenderInterpolatedPlaybackFrame respects low power interval`() {
        assertFalse(
            shouldRenderInterpolatedPlaybackFrame(
                lastRenderedFrameNanos = 1_000_000_000L,
                frameNanos = 1_033_000_000L,
                frameIntervalNanos = InterpolatedPlaybackLowPowerFrameIntervalNanos
            )
        )
        assertTrue(
            shouldRenderInterpolatedPlaybackFrame(
                lastRenderedFrameNanos = 1_000_000_000L,
                frameNanos = 1_067_000_000L,
                frameIntervalNanos = InterpolatedPlaybackLowPowerFrameIntervalNanos
            )
        )
    }

    @Test
    fun `resolvePlayedLyricViewportOffset keeps normal lyrics above the lower viewport area`() {
        val offset = resolvePlayedLyricViewportOffset(
            viewportHeight = 1_000.dp,
            keepAliveZone = 108.dp,
            minimumOffset = 48.dp,
            playedLyricViewportFraction = 0.30f,
            focusedLineVisualCompensation = 18.dp,
            topFadeLength = 80.dp
        )

        assertEquals(210.dp, offset)
    }

    @Test
    fun `resolvePlayedLyricViewportOffset keeps focused line below top fade on short viewports`() {
        val offset = resolvePlayedLyricViewportOffset(
            viewportHeight = 400.dp,
            keepAliveZone = 108.dp,
            minimumOffset = 48.dp,
            playedLyricViewportFraction = 0.30f,
            focusedLineVisualCompensation = 18.dp,
            topFadeLength = 80.dp
        )

        assertEquals(122.dp, offset)
    }
}
