package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.script

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.lyrics.align.AlignedLyricLine
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.applyLyricAlignment
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLrc
import moe.ouom.neriplayer.lyrics.script.ChineseScript
import moe.ouom.neriplayer.lyrics.script.ChineseScriptConverter
import moe.ouom.neriplayer.ui.component.lyrics.AdvancedLyricsPreparationInput
import moe.ouom.neriplayer.ui.component.lyrics.inScript
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LoadedLyricsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.common.R as CoreCommonR

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w412dp-h900dp")
class ReaderScriptLyricsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val converter = ChineseScript.TAIWAN.converter
    private val line = LyricEntry("以后的头发", 0L, 1_000L)
    private val translation = LyricEntry("说爱你", 0L, 1_000L)
    private val romanized = LyricEntry("yi hou", 0L, 1_000L)
    private val ttml = """
        <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
            <body><div>
                <p begin="00:00:01.000" end="00:00:03.000">
                    <span begin="00:00:01.000" end="00:00:02.000">你的头</span><span begin="00:00:02.000" end="00:00:03.000">发</span>
                    <span ttm:role="x-bg" begin="00:00:01.000" end="00:00:02.000">
                        <span begin="00:00:01.000" end="00:00:02.000">以后</span>
                        <span ttm:role="x-translation">心里话</span>
                    </span>
                    <span ttm:role="x-translation">说爱你</span>
                </p>
            </div></body>
        </tt>
    """.trimIndent()

    private fun loaded(raw: String?, lines: List<LyricEntry>) = LoadedLyricsState(
        rawLyrics = raw,
        rawTranslatedLyrics = null,
        rawPhoneticLyrics = null,
        lyrics = lines,
        translatedLyrics = listOf(translation),
        phoneticLyrics = listOf(romanized),
        plainLyrics = lines,
        plainTranslatedLyrics = listOf(translation),
        embeddedPhoneticLyrics = emptyList()
    )

    private fun LoadedLyricsState.wordTimed(): LoadedLyricsState = withWordTimes(
        applyLyricAlignment(
            lyrics,
            LyricAlignment(
                listOf(AlignedLyricLine(0, intArrayOf(2, 5), intArrayOf(0, 400), intArrayOf(400, 900), trusted = true)), 0, true
            ),
            lyricOffsetMs = 0L
        )
    )

    private fun LoadedLyricsState.advancedEntry() = advancedLyricsPreparation.entryFor(
        AdvancedLyricsPreparationInput(rawLyrics, rawTranslatedLyrics, lyrics, emptyList(), false)
    )

    private fun LoadedLyricsState.onScreen(): SyncedLyrics = advancedLyricsPreparation.shown(advancedEntry())

    private fun LoadedLyricsState.advancedLines(): SyncedLyrics {
        runBlocking { advancedEntry().prepare() }
        return checkNotNull(advancedEntry().ready)
    }

    @Test
    fun `the page shows the reader's script and keeps the original text`() {
        val source = loaded("[00:00.00]以后的头发", listOf(line))
        val shown = source.inScript(converter)

        assertEquals(listOf("以後的頭髮"), shown.lyrics.map { it.text })
        assertEquals(listOf("以後的頭髮"), shown.plainLyrics.map { it.text })
        assertEquals(listOf("說愛你"), shown.translatedLyrics.map { it.text })
        assertEquals(listOf("說愛你"), shown.plainTranslatedLyrics.map { it.text })
        assertEquals(source.phoneticLyrics, shown.phoneticLyrics)
        assertEquals(source.rawLyrics, shown.rawLyrics)
        assertEquals(listOf(line), source.lyrics)
        assertSame(source.lyrics, shown.originalLyrics)
        assertSame(shown, source.inScript(converter))
    }

    @Test
    fun `advanced lyrics parsed from the original text are converted across syllables`() {
        val shown = loaded(ttml, emptyList()).inScript(converter).advancedLines().lines.single() as KaraokeLine.MainKaraokeLine
        val backing = checkNotNull(shown.accompanimentLines).single()

        assertEquals(listOf("你的頭", "髮"), shown.syllables.map { it.content.trim() })
        assertEquals("說愛你", shown.translation)
        assertEquals(listOf("以後"), backing.syllables.map { it.content.trim() })
        assertEquals("心裡話", backing.translation)
    }

    @Test
    fun `converted lyrics stay on screen until the word-timed ones are laid out`() {
        val source = loaded(null, listOf(line))
        val laidOut = source.inScript(converter).advancedLines()

        val timed = source.wordTimed().inScript(converter)
        assertSame(laidOut, timed.onScreen())

        assertEquals("以後的頭髮", (timed.advancedLines().lines.single() as KaraokeLine).syllables.joinToString("") { it.content })
        assertNotSame(laidOut, timed.onScreen())
    }

    @Test
    fun `turning the conversion off or changing the script does not blank the lyrics`() {
        val source = loaded(null, listOf(line))
        val taiwan = source.inScript(converter).advancedLines()
        assertSame(taiwan, source.onScreen())

        val hongKong = source.inScript(ChineseScript.HONG_KONG.converter)
        assertSame(taiwan, hongKong.onScreen())
        val laidOut = hongKong.advancedLines()
        assertSame(laidOut, source.onScreen())

        assertEquals(listOf(SyncedLine("以后的头发", null, 0, 1_000)), source.advancedLines().lines)
        assertNotSame(laidOut, source.onScreen())
    }

    @Test
    fun `the switch does not blank word-timed lyrics that are still being laid out`() {
        val converting = loaded(null, listOf(line))
        val converted = converting.inScript(converter).advancedLines()
        val timed = converting.wordTimed()
        assertSame(converted, timed.inScript(converter).onScreen())
        assertSame(converted, timed.onScreen())

        val original = loaded(null, listOf(line))
        val laidOut = original.advancedLines()
        val timedOriginal = original.wordTimed()
        assertSame(laidOut, timedOriginal.onScreen())
        assertSame(laidOut, timedOriginal.inScript(converter).onScreen())
    }

    @Test
    fun `lyrics on screen outlast word times that change faster than they can be laid out`() {
        val source = loaded(null, listOf(line))
        val laidOut = source.inScript(converter).advancedLines()
        repeat(6) { assertSame(laidOut, source.wordTimed().inScript(converter).onScreen()) }
    }

    @Test
    fun `a word-timed Japanese line in kanji only keeps its characters beside a word-timed translation`() {
        val lrc = """
            [00:01.00]<00:01.00>君の<00:01.50>声が<00:02.00>
            [00:01.00]<00:01.00>你的<00:01.50>声音<00:02.00>
            [00:02.00]<00:02.00>未<00:02.50>来<00:03.00>
            [00:02.00]<00:02.00>未<00:02.50>来<00:03.00>
        """.trimIndent()
        val shown = loaded(lrc, parseNeteaseLrc(lrc)).inScript(converter).advancedLines().lines

        assertEquals(
            listOf("君の声が", "你的聲音", "未来", "未來"),
            shown.map { line -> (line as KaraokeLine).syllables.joinToString("") { it.content } }
        )
    }

    @Test
    fun `plain lines are converted and foreign lyrics are left alone`() {
        val plain = SyncedLyrics(listOf(SyncedLine("以后的头发", "I love you", 0, 1_000), SyncedLine("yeah", null, 1_000, 2_000)))
        assertEquals(
            listOf(SyncedLine("以後的頭髮", "I love you", 0, 1_000), SyncedLine("yeah", null, 1_000, 2_000)),
            plain.inScript(converter).lines
        )
        val foreign = SyncedLyrics(listOf(SyncedLine("時間が流れて", null, 0, 1_000)))
        assertSame(foreign, foreign.inScript(converter))
    }

    @Test
    fun `karaoke lines without translation or backing keep their shape`() {
        fun syllables(text: String) = text.map { KaraokeSyllable(it.toString(), 0, 1_000) }
        val main = KaraokeLine.MainKaraokeLine(syllables("以后的头发"), null, KaraokeAlignment.Unspecified, 0, 1_000)
        val backing = KaraokeLine.AccompanimentKaraokeLine(syllables("说爱你"), null, KaraokeAlignment.Unspecified, 0, 1_000)

        assertEquals(
            listOf(main.copy(syllables = syllables("以後的頭髮")), backing.copy(syllables = syllables("說愛你"))),
            SyncedLyrics(listOf(main, backing)).inScript(converter).lines
        )
    }

    @Test
    fun `the page follows the switch and the language while it is open`() {
        val source = loaded(null, listOf(line))
        val converters = MutableStateFlow<ChineseScriptConverter?>(null)
        lateinit var shown: LoadedLyricsState
        composeRule.setContent { shown = rememberReaderScriptLyrics(source, converters) }
        composeRule.runOnIdle { assertSame(source, shown) }

        converters.value = converter
        composeRule.runOnIdle { assertEquals("說愛你", shown.translatedLyrics.single().text) }
        converters.value = ChineseScript.HONG_KONG.converter
        composeRule.runOnIdle { assertEquals("説愛你", shown.translatedLyrics.single().text) }
        converters.value = null
        composeRule.runOnIdle { assertSame(source, shown) }
    }

    @Test
    fun `the switch shows and saves the setting`() {
        val setting = AutoSettingsSchema.display.lyricChineseConversionEnabled
        val saved = MutableStateFlow(false)
        val repository = mock(SettingsRepository::class.java)
        `when`(repository.settingFlow(setting)).thenReturn(saved)
        composeRule.setContent { LyricChineseConversionToggle(repository) }

        val title = ApplicationProvider.getApplicationContext<Application>()
            .getString(CoreCommonR.string.settings_lyric_chinese_conversion)
        composeRule.onNodeWithText(title).assertIsDisplayed()
        composeRule.onNode(isToggleable()).assertIsOff().performClick()
        composeRule.runOnIdle { runBlocking { verify(repository).setSetting(setting, true) } }
        saved.value = true
        composeRule.onNode(isToggleable()).assertIsOn()
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun `there is no switch without a Chinese system language`() {
        composeRule.setContent { LyricChineseConversionToggle(mock(SettingsRepository::class.java)) }
        composeRule.onAllNodes(isToggleable()).assertCountEquals(0)
    }
}
