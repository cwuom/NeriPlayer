package moe.ouom.neriplayer.ui.component.lyrics

import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignController
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignUpdate
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.lyrics.align.AlignedLyricLine
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.applyLyricAlignment
import moe.ouom.neriplayer.lyrics.align.applyLyricShift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import moe.ouom.neriplayer.common.R as CoreCommonR

class WordAlignmentStatusTest {
    private val plain = listOf(LyricEntry("晴天", 1_000L, 2_000L))
    private val ready = LyricAlignSetup(enabled = true, install = KaraokeInstallState.Installed)

    @Test
    fun `before it is turned on the row explains what it does`() {
        val text = CoreCommonR.string.settings_lyric_word_alignment_desc
        val off = LyricAlignSetup(install = KaraokeInstallState.NotInstalled)

        assertEquals(WordAlignmentStatus(text, actions = listOf(WordAlignmentAction.IMPORT)), wordAlignmentStatus(off))
        assertEquals(WordAlignmentStatus(text), wordAlignmentStatus(off, song(LyricAlignUpdate.Idle)))
        assertEquals(WordAlignmentStatus(text), wordAlignmentStatus(LyricAlignSetup(enabled = true)))
    }

    @Test
    fun `once installed the download is no longer mentioned`() {
        assertEquals(WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_ready), wordAlignmentStatus(ready))
    }

    @Test
    fun `a device without a runtime says so`() {
        val status = wordAlignmentStatus(LyricAlignSetup(supported = false))

        assertEquals(WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_device), status)
    }

    @Test
    fun `the model can be deleted from settings while it is off`() {
        val off = ready.copy(enabled = false)

        assertEquals(listOf(WordAlignmentAction.DELETE), wordAlignmentStatus(off).actions)
        assertTrue(wordAlignmentStatus(off, song(LyricAlignUpdate.Idle)).actions.isEmpty())
    }

    @Test
    fun `a restored setting offers the download instead of starting it`() {
        val status = wordAlignmentStatus(LyricAlignSetup(enabled = true, install = KaraokeInstallState.NotInstalled))

        assertEquals(listOf(WordAlignmentAction.DOWNLOAD, WordAlignmentAction.IMPORT), status.actions)
    }

    @Test
    fun `the download shows how far it is once the size is known`() {
        val connecting = installing(KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, 0L, 0L))
        assertEquals(CoreCommonR.string.karaoke_downloading_connecting, connecting.text)
        assertEquals(UNKNOWN_PROGRESS, connecting.progress)

        val downloading = installing(KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, 2_500_000L, 10_000_000L))
        assertEquals(CoreCommonR.string.karaoke_downloading_model, downloading.text)
        assertEquals(2, downloading.arguments.size)
        assertEquals(0.25f, downloading.progress)
    }

    @Test
    fun `every failure has its own words and can be tried again`() {
        val texts = KaraokeInstallFailure.entries.associateWith { failure ->
            val status = installing(KaraokeInstallState.Failed(failure))
            assertTrue(WordAlignmentAction.IMPORT in status.actions)
            status.text
        }

        assertEquals(CoreCommonR.string.lyric_word_alignment_not_published, texts[KaraokeInstallFailure.NOT_PUBLISHED])
        // 那边的说法会让用户去“模型”里找导入，这里没有那个地方
        assertFalse(CoreCommonR.string.karaoke_install_failed_not_published in texts.values)
        assertEquals(KaraokeInstallFailure.entries.size, texts.values.toSet().size)
    }

    @Test
    fun `after choosing the wrong files the first button chooses again`() {
        fun actions(failure: KaraokeInstallFailure) = installing(KaraokeInstallState.Failed(failure)).actions

        val again = listOf(WordAlignmentAction.IMPORT, WordAlignmentAction.DOWNLOAD)
        assertEquals(again, actions(KaraokeInstallFailure.UNRECOGNIZED_FILE))
        assertEquals(again, actions(KaraokeInstallFailure.INCOMPLETE_FILES))
        assertEquals(listOf(WordAlignmentAction.RETRY, WordAlignmentAction.IMPORT), actions(KaraokeInstallFailure.STORAGE))
        // 只有连不上 GitHub 时，换代理才有用
        assertEquals(
            listOf(WordAlignmentAction.RETRY, WordAlignmentAction.USE_PROXY, WordAlignmentAction.IMPORT),
            actions(KaraokeInstallFailure.NETWORK)
        )
        assertEquals(
            WordAlignmentStatus(CoreCommonR.string.karaoke_importing, progress = UNKNOWN_PROGRESS),
            installing(KaraokeInstallState.Importing)
        )
    }

    @Test
    fun `the row follows the current song`() {
        val aligned = applyLyricAlignment(
            plain,
            LyricAlignment(
                listOf(AlignedLyricLine(0, intArrayOf(1, 2), intArrayOf(0, 5), intArrayOf(5, 9), trusted = true)), 0, true
            ),
            lyricOffsetMs = 0L
        )
        mapOf(
            LyricAlignUpdate.WaitingForAudio to CoreCommonR.string.lyric_word_alignment_waiting,
            LyricAlignUpdate.Listening(0f) to CoreCommonR.string.lyric_word_alignment_reading,
            LyricAlignUpdate.Listening(0.426f) to CoreCommonR.string.lyric_word_alignment_listening,
            LyricAlignUpdate.Aligned(aligned, 1, 2) to CoreCommonR.string.lyric_word_alignment_done,
            LyricAlignUpdate.NoMatch to CoreCommonR.string.lyric_word_alignment_no_match,
            LyricAlignUpdate.UnsupportedLyrics to CoreCommonR.string.lyric_word_alignment_language,
            LyricAlignUpdate.Failed to CoreCommonR.string.lyric_word_alignment_failed,
            LyricAlignUpdate.Idle to CoreCommonR.string.lyric_word_alignment_ready
        ).forEach { (update, text) -> assertEquals("$update", text, wordAlignmentStatus(ready, song(update)).text) }

        val listening = wordAlignmentStatus(ready, song(LyricAlignUpdate.Listening(0.426f)))
        assertEquals(listOf<Any>(43), listening.arguments)
        assertEquals(0.426f, listening.progress)
        assertEquals(listOf<Any>(1, 2), wordAlignmentStatus(ready, song(LyricAlignUpdate.Aligned(aligned, 1, 2))).arguments)
    }

    @Test
    fun `songs that need no alignment say why`() {
        val worded = plain.map { it.copy(words = listOf(WordTiming(1_000L, 2_000L, 2))) }

        assertEquals(
            WordAlignmentStatus(
                CoreCommonR.string.lyric_word_alignment_native, actions = listOf(WordAlignmentAction.RECALIBRATE)
            ),
            wordAlignmentStatus(ready, SongWordAlignment(worded, LyricAlignUpdate.Idle))
        )
        assertEquals(
            CoreCommonR.string.lyric_word_alignment_no_lyrics,
            wordAlignmentStatus(ready, SongWordAlignment(emptyList(), LyricAlignUpdate.Idle)).text
        )
    }

    @Test
    fun `a song being recalibrated can go back at any time`() {
        val worded = plain.map { it.copy(words = listOf(WordTiming(1_000L, 2_000L, 2))) }
        val aligned = LyricAlignUpdate.Aligned(applyLyricAlignment(worded, LyricAlignment(emptyList(), 0, true), 0L), 1, 2)
        fun status(update: LyricAlignUpdate) = wordAlignmentStatus(ready, SongWordAlignment(worded, update))

        val restore = listOf(WordAlignmentAction.RESTORE)
        assertEquals(
            WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_recalibrated, listOf(1, 2), actions = restore),
            status(aligned)
        )
        listOf(LyricAlignUpdate.WaitingForAudio, LyricAlignUpdate.Listening(0.5f), LyricAlignUpdate.NoMatch, LyricAlignUpdate.Failed)
            .forEach { update ->
                assertEquals(progressStatus(update).copy(actions = restore), status(update))
                assertTrue(wordAlignmentStatus(ready, song(update)).actions.isEmpty())
            }
        assertEquals(CoreCommonR.string.lyric_word_alignment_ready, progressStatus(LyricAlignUpdate.Idle).text)
    }

    @Test
    fun `lyrics that were only moved can still be replaced or put back`() {
        val worded = plain.map { it.copy(words = listOf(WordTiming(1_000L, 2_000L, 2))) }
        val moved = LyricAlignUpdate.Aligned(applyLyricShift(worded, 200L, 0L), 1, 2, shiftOnly = true)

        assertEquals(
            WordAlignmentStatus(
                CoreCommonR.string.lyric_word_alignment_shifted,
                actions = listOf(WordAlignmentAction.RECALIBRATE, WordAlignmentAction.RESTORE)
            ),
            wordAlignmentStatus(ready, SongWordAlignment(worded, moved))
        )
        assertEquals(
            CoreCommonR.string.lyric_word_alignment_ready_always,
            wordAlignmentStatus(ready.copy(alwaysCalibrate = true)).text
        )
    }

    @Test
    fun `actions reach the controller`() {
        val controller = mock(LyricAlignController::class.java)

        var chosen = 0

        val recalibrated = ArrayList<Boolean>()
        WordAlignmentAction.entries.forEach { controller.perform(it, recalibrated::add) { chosen++ } }
        assertEquals(listOf(true, false), recalibrated)

        // 下载、重试，以及同意使用代理以后
        verify(controller, times(3)).download()
        verify(controller).delete()
        assertEquals(1, chosen)
    }

    private fun installing(install: KaraokeInstallState) =
        wordAlignmentStatus(LyricAlignSetup(enabled = true, install = install))

    private fun song(update: LyricAlignUpdate) = SongWordAlignment(plain, update)
}
