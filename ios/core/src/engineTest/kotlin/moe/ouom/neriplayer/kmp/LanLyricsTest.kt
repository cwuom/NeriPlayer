package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import moe.ouom.neriplayer.data.model.lan.LanSharedPresentation
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.kmp.lan.toLyrics
import moe.ouom.neriplayer.kmp.lan.toShared
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.lyrics.Lyrics
import moe.ouom.neriplayer.kmp.lyrics.LyricsAssembler
import moe.ouom.neriplayer.lanltw.media.LanPresentationCodec
import moe.ouom.neriplayer.lyrics.parser.matchTranslationsToLineIndices

/** 房主把歌词发给成员：发出去、收回来各走一遍真的编码，两边看到的要一样 */
class LanLyricsTest {
    /** 前一行还没唱完，后一行已经开始，而且只有后一行有音译 */
    private val overlapping = "[1000,8000](1000,8000,0)青い空を見上げて\n[5000,2000](5000,2000,0)君の声が聞こえる\n[9000,2000](9000,2000,0)ずっとそばにいるよ"

    private fun sent(lyrics: Lyrics): LanSharedPresentation =
        LanPresentationCodec.decode(LanPresentationCodec.encode(lyrics.copy(source = LyricSource.NETEASE).toShared(LanSharedPresentation("歌", "歌手", "专辑"))))

    @Test
    fun romajiWithoutTimesStaysWithItsLineOnEveryDevice() {
        val host = LyricsAssembler.fromText(overlapping, 60_000, "[00:05.00]听见你的声音", "kimi no koe ga kikoeru\nzutto soba ni iru yo")
        assertEquals(listOf(null, "kimi no koe ga kikoeru", "zutto soba ni iru yo"), host.lines.map { it.romanized })
        assertArrivesOnItsLine(host)
    }

    /** 两行同时开始，只有前一行有音译 */
    @Test
    fun romajiOfLinesThatStartTogetherStaysWithItsLineOnEveryDevice() {
        val host = LyricsAssembler.fromText("[00:01.00]きみのこえ\n[00:01.00]你的声音\n[00:05.00]そらをみて\n[00:05.00]看天空", 60_000, romanized = "kimi no koe\nsora wo mite")
        assertEquals(listOf("kimi no koe", null, "sora wo mite", null), host.lines.map { it.romanized })
        assertArrivesOnItsLine(host)
    }

    private fun assertArrivesOnItsLine(host: Lyrics) {
        val shared = sent(host)
        val shown = host.lines.map { it.romanized }
        assertEquals(shown, shared.toLyrics()?.lines?.map { it.romanized })
        assertTrue(shared.romanized.all { it.borrowsTime })
        // 安卓成员用同一套配对，旧版本不认识 borrowsTime
        val lines = shared.lyrics.map { LyricEntry(it.text, it.startTimeMs, it.endTimeMs) }
        for (knowsBorrowedTimes in listOf(true, false)) {
            val romanized = shared.romanized.map { LyricEntry(it.text, it.startTimeMs, it.endTimeMs, borrowsTime = it.borrowsTime && knowsBorrowedTimes) }
            val onAndroid = matchTranslationsToLineIndices(lines, romanized)
            assertEquals(shown, lines.indices.map { onAndroid[it]?.text }, "knows borrowed times: $knowsBorrowedTimes")
        }
    }

    @Test
    fun timedRomajiAndTranslationsArriveAsBefore() {
        val original = "[00:01.00]頭の中\n[00:04.50]整理される"
        val host = LyricsAssembler.fromText(original, 60_000, "[00:01.00]脑海里", "[00:01.00]a ta ma\n[00:04.50]se i ri")
        val shared = sent(host)
        assertEquals(host.copy(source = LyricSource.ROOM), shared.toLyrics())
        assertTrue(shared.translations.none { it.borrowsTime })
        assertTrue(sent(LyricsAssembler.fromText(original, 60_000)).romanized.isEmpty())
    }
}
