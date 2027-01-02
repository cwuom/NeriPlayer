package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignController
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignUpdate
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAligner
import moe.ouom.neriplayer.core.player.lyrics.align.LyricOffsetUpdate
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.lyrics.align.AlignedLyricLine
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.applyLyricAlignment
import moe.ouom.neriplayer.ui.component.lyrics.AdvancedLyricsPreparationInput
import moe.ouom.neriplayer.ui.component.lyrics.SongWordAlignment
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentAction
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.common.R as CoreCommonR

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w360dp-h800dp")
class NowPlayingWordAlignmentTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val song = SongItem(1L, "song", "artist", "album", 1L, 60_000L, null)
    private val source = buildNowPlayingFastLyricsState(
        rawLyrics = "[00:01.00]晴天\n[00:03.00]花海",
        rawTranslatedLyrics = "[00:01.00]sunny\n[00:03.00]flowers",
        rawPhoneticLyrics = "[00:01.00]qing tian\n[00:03.00]hua hai"
    )

    /** 第二行实际晚了一秒才唱 */
    private val aligned = applyLyricAlignment(
        source.lyrics,
        LyricAlignment(
            listOf(
                AlignedLyricLine(0, intArrayOf(1, 2), intArrayOf(1_000, 1_500), intArrayOf(1_500, 2_000), trusted = true),
                AlignedLyricLine(1, intArrayOf(1, 2), intArrayOf(4_000, 4_500), intArrayOf(4_500, 5_000), trusted = true)
            ),
            offsetMs = 0,
            timed = true
        ),
        lyricOffsetMs = 0L
    )
    private val result = LyricAlignUpdate.Aligned(aligned, 2, 2)

    @Test
    fun `translations and romanization move with their lines`() {
        val timed = source.withWordTimes(aligned)

        assertEquals(listOf(1_000L, 4_000L), timed.lyrics.map { it.startTimeMs })
        assertEquals(listOf(1_000L, 4_000L), timed.translatedLyrics.map { it.startTimeMs })
        assertEquals(listOf(1_000L, 4_000L), timed.effectivePhoneticLyrics().map { it.startTimeMs })
        assertEquals(listOf("sunny", "flowers"), timed.plainTranslatedLyrics.map { it.text })
        assertEquals(listOf(true, true), timed.plainLyrics.map { it.words.isNullOrEmpty() })
        assertNull(timed.rawTranslatedLyrics)
    }

    @Test
    fun `a separate translation still wins over the one inside the lyrics`() {
        val embedded = applyLyricAlignment(
            source.lyrics.map { it.copy(translation = "inside") },
            LyricAlignment(
                listOf(AlignedLyricLine(0, intArrayOf(2), intArrayOf(1_000), intArrayOf(2_000), trusted = true)), 0, true
            ),
            lyricOffsetMs = 0L
        )

        assertEquals(listOf(null, null), source.withWordTimes(embedded).lyrics.map { it.translation })
        assertEquals("", source.copy(rawTranslatedLyrics = "").withWordTimes(embedded).rawTranslatedLyrics)
        val only = source.copy(rawTranslatedLyrics = null).withWordTimes(embedded)
        assertEquals(listOf<String?>("inside", "inside"), only.lyrics.map { it.translation })
    }

    @Test
    fun `the raw word timed text is dropped so the page cannot parse the old times again`() {
        val yrc = "[1000,2000](1000,500,0)晴(1500,500,0)天"

        assertNull(source.copy(rawLyrics = yrc).withWordTimes(aligned).rawLyrics)
        assertEquals(source.rawLyrics, source.withWordTimes(aligned).rawLyrics)
    }

    @Test
    fun `recalibrating measuring and tuning reach the aligner with the current offset`() {
        val aligner = alignerOf { flowOf(LyricAlignUpdate.Idle) }
        val measured = flowOf(LyricOffsetUpdate.Measured(5L))
        lateinit var alignment: NowPlayingWordAlignment
        var offset by mutableLongStateOf(0L)
        val early = NowPlayingWordAlignment(song, source.lyrics, { 0L }) { aligner }
        early.recalibrate(true)
        early.onOffsetCommitted()
        assertTrue(early.hasOffset)
        runBlocking { assertNull(early.measureOffset().firstOrNull()) }

        composeRule.setContent { alignment = rememberNowPlayingWordAlignment(song, source.lyrics, offset) { aligner } }
        composeRule.runOnIdle { offset = 250L }
        composeRule.waitUntil(TIMEOUT_MS) { mockingDetails(aligner).invocations.isNotEmpty() }
        composeRule.runOnIdle {
            alignment.recalibrate(true)
            alignment.recalibrate(false)
            alignment.onOffsetCommitted()
        }

        verify(aligner).recalibrate(song, source.lyrics)
        verify(aligner).restore(source.lyrics)
        verify(aligner).forgetOffset(song, source.lyrics)
        assertTrue(mockingDetails(aligner).invocations.none { it.method.name == "measureOffset" })
        assertNotSame(measured, alignment.measureOffset())
        assertTrue(mockingDetails(aligner).invocations.any { it.method.name == "measureOffset" })
    }

    @Test
    fun `the old layout stays on screen until the new one is ready`() {
        val timed = source.withWordTimes(aligned)
        val before = AdvancedLyricsPreparationInput(source.rawLyrics, source.rawTranslatedLyrics, source.lyrics, source.translatedLyrics, false)
        val after = AdvancedLyricsPreparationInput(timed.rawLyrics, null, timed.lyrics, timed.translatedLyrics, false)
        val preparation = timed.advancedLyricsPreparation
        fun shownFor(input: AdvancedLyricsPreparationInput) = preparation.shown(preparation.entryFor(input))
        val old = source.advancedLyricsPreparation.entryFor(before)
        assertTrue(source.advancedLyricsPreparation.shown(old).lines.isEmpty())
        assertTrue(shownFor(after).lines.isEmpty())

        runBlocking { old.prepare() }
        assertSame(old.ready, shownFor(after))
        // 音译和翻译的显示方式不同，不能互相顶替
        assertTrue(shownFor(after.copy(showPhoneticAsTranslation = true)).lines.isEmpty())

        val new = preparation.entryFor(after)
        runBlocking { new.prepare() }
        assertSame(new.ready, shownFor(after))
        assertNotSame(old.ready, new.ready)
    }

    @Test
    fun `lyrics change once the result is there and go back for the next song`() {
        val updates = MutableStateFlow<LyricAlignUpdate>(LyricAlignUpdate.WaitingForAudio)
        var current by mutableStateOf<SongItem?>(song)
        var offset by mutableLongStateOf(0L)
        val offsets = ArrayList<Long>()
        val aligner = alignerOf { readOffset ->
            flow {
                offsets += readOffset()
                emitAll(updates)
            }
        }
        lateinit var shown: LoadedLyricsState
        lateinit var alignment: NowPlayingWordAlignment
        composeRule.setContent {
            alignment = rememberNowPlayingWordAlignment(current, source.lyrics, offset) { aligner }
            shown = rememberWordTimedLyrics(source, alignment)
        }
        composeRule.waitUntil(TIMEOUT_MS) { alignment.update == LyricAlignUpdate.WaitingForAudio }
        assertSame(source, shown)

        updates.value = LyricAlignUpdate.Listening(0.5f)
        composeRule.waitUntil(TIMEOUT_MS) { alignment.update == LyricAlignUpdate.Listening(0.5f) }
        assertSame(source, shown)

        updates.value = result
        composeRule.waitUntil(TIMEOUT_MS) { alignment.aligned != null }
        composeRule.runOnIdle { assertEquals(aligned.lyrics, shown.lyrics) }

        updates.value = LyricAlignUpdate.WaitingForAudio
        composeRule.runOnIdle {
            offset = 300L
            current = song.copy(id = 2L)
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(TIMEOUT_MS) { offsets.size == 2 }
        composeRule.runOnIdle {
            assertSame(source, shown)
            assertEquals(listOf(0L, 300L), offsets)
        }
    }

    @Test
    fun `without an aligner or a song the lyrics stay as they are`() {
        var current by mutableStateOf<SongItem?>(song)
        var lookups = 0
        lateinit var shown: LoadedLyricsState
        composeRule.setContent {
            val alignment = rememberNowPlayingWordAlignment(current, source.lyrics, 0L) {
                lookups++
                null
            }
            shown = rememberWordTimedLyrics(source, alignment)
        }
        composeRule.waitUntil(TIMEOUT_MS) { lookups == 1 }
        composeRule.runOnIdle { assertSame(source, shown) }

        composeRule.runOnIdle { current = null }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertSame(source, shown)
            assertEquals(1, lookups)
        }
    }

    @Test
    fun `the row switches the feature and follows the download`() {
        var setup by mutableStateOf(LyricAlignSetup(install = KaraokeInstallState.NotInstalled))
        val actions = ArrayList<WordAlignmentAction>()
        val changes = ArrayList<Boolean>()
        composeRule.setContent {
            NeriTheme(followSystemDark = false, forceDark = true, dynamicColor = false, seedColorHex = "885522", uiStyle = UiStyle.Clean) {
                LyricWordAlignmentItem(
                    setup = setup,
                    song = SongWordAlignment(source.lyrics, result),
                    onEnabledChange = { changes += it },
                    onAction = { actions += it }
                )
            }
        }
        composeRule.onNode(isToggleable()).assertIsOff().performClick()
        composeRule.runOnIdle { assertEquals(listOf(true), changes) }

        setup = LyricAlignSetup(enabled = true, install = KaraokeInstallState.Failed(KaraokeInstallFailure.NOT_PUBLISHED))
        composeRule.onNode(isToggleable()).assertIsOn()
        composeRule.onNodeWithText(application.getString(CoreCommonR.string.lyric_word_alignment_not_published)).assertIsDisplayed()
        composeRule.onNodeWithText(application.getString(CoreCommonR.string.karaoke_download_retry)).performClick()
        composeRule.runOnIdle { assertEquals(listOf(WordAlignmentAction.RETRY), actions) }

        setup = setup.copy(
            install = KaraokeInstallState.Downloading(
                KaraokeDownloadStage.MODEL, 5L, 10L
            )
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("wordAlignmentProgress").assertRangeInfoEquals(ProgressBarRangeInfo(0.5f, 0f..1f, 0))

        setup = setup.copy(install = KaraokeInstallState.Installed)
        composeRule.onNodeWithText(application.getString(CoreCommonR.string.lyric_word_alignment_done, 2, 2)).assertIsDisplayed()
    }

    @Test
    fun `the row in the player shows the current song and reaches the controller`() {
        val controller = mock(LyricAlignController::class.java)
        `when`(controller.state).thenReturn(
            MutableStateFlow(LyricAlignSetup(enabled = true, install = KaraokeInstallState.Installed))
        )
        val noLyrics = NowPlayingWordAlignment(song, emptyList(), { 0L }) { null }
        var shown by mutableStateOf<ShownLyrics?>(null)
        composeRule.setContent {
            CompositionLocalProvider(LocalShownLyrics provides shown) { LyricWordAlignmentToggle(controller) }
        }
        composeRule.onNodeWithText(application.getString(CoreCommonR.string.lyric_word_alignment_ready)).assertIsDisplayed()

        shown = ShownLyrics(source, 0L, noLyrics)
        composeRule.onNodeWithText(application.getString(CoreCommonR.string.lyric_word_alignment_no_lyrics)).assertIsDisplayed()

        composeRule.onAllNodes(isToggleable()).onFirst().assertIsOn().performClick()
        composeRule.runOnIdle { verify(controller).setEnabled(false) }
    }

    @Test
    fun `always calibrating can only be switched while the feature is on`() {
        val controller = mock(LyricAlignController::class.java)
        val setup = MutableStateFlow(LyricAlignSetup(install = KaraokeInstallState.Installed))
        `when`(controller.state).thenReturn(setup)
        composeRule.setContent { LyricWordAlignmentToggle(controller) }
        val always = application.getString(CoreCommonR.string.settings_lyric_always_calibrate)
        composeRule.onNodeWithText(always).assertDoesNotExist()

        setup.value = setup.value.copy(enabled = true)
        composeRule.onNodeWithText(always).assertIsDisplayed()
        composeRule.onAllNodes(isToggleable()).onLast().assertIsOff().performClick()

        composeRule.runOnIdle { verify(controller).setAlwaysCalibrate(true) }
    }

    @Test
    fun `the row is hidden while the player is not running`() {
        // 同一个进程里先跑的测试可能已经把播放器装上了
        val previousPlayer = PlayerDependencies.replaceForTest(null)
        try {
            composeRule.setContent { LyricWordAlignmentToggle() }

            composeRule.onNode(isToggleable()).assertDoesNotExist()
        } finally {
            PlayerDependencies.replaceForTest(previousPlayer)
        }
    }

    private fun alignerOf(updates: (() -> Long) -> Flow<LyricAlignUpdate>): LyricAligner =
        mock(LyricAligner::class.java) { invocation ->
            @Suppress("UNCHECKED_CAST")
            (invocation.arguments.getOrNull(2) as? () -> Long)?.let(updates)
        }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
