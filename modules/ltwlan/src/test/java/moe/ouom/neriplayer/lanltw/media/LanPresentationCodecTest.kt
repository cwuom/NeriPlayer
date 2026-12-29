package moe.ouom.neriplayer.lanltw.media

import moe.ouom.neriplayer.data.model.lan.*
import org.junit.Assert.*
import org.junit.Test

class LanPresentationCodecTest {
    @Test fun oversizedOrInvalidLyricsDoNotBlockCoverTransfer() {
        val cover = LanFileResource("828e9f4d-c65d-4638-abf2-6a1ea63442e6", "a".repeat(64), 100, "image/png")
        val presentation = LanSharedPresentation("Song", "Artist", "Album", cover = cover)
        val longLine = LanSharedLyricLine("字".repeat(16_000), 0, 1000)
        val oversized = presentation.copy(lyrics = List(180) { longLine })
        val invalid = presentation.copy(translations = listOf(longLine.copy(startTimeMs = -1)))
        for (value in listOf(oversized, invalid)) {
            assertEquals(presentation, LanPresentationCodec.decode(LanPresentationCodec.encodeForTransfer(value)))
        }
    }

    @Test fun translationsThatDoNotFitLeaveTheOriginalLyrics() {
        val line = LanSharedLyricLine("words", 0, 1000)
        val value = LanSharedPresentation("Song", "Artist", "Album", lyrics = listOf(line))
        val long = List(180) { line.copy(text = "字".repeat(16_000)) }
        for (extra in listOf(value.copy(translations = long), value.copy(romanized = long), value.copy(romanized = listOf(line.copy(startTimeMs = -1))))) {
            assertEquals(value, LanPresentationCodec.decode(LanPresentationCodec.encodeForTransfer(extra)))
        }
    }

    @Test fun roundTripRetainsResolvedUserMetadataAndWordTimings() {
        val line = LanSharedLyricLine("custom lyric", 100, 500,
            listOf(LanSharedWordTiming(100, 500, 12)), "translation")
        val value = LanSharedPresentation("Custom title", "Custom artist", "Album", -120,
            listOf(line), listOf(line.copy(text = "translation")), listOf(line.copy(text = "romanized", borrowsTime = true)))
        assertEquals(value, LanPresentationCodec.decode(LanPresentationCodec.encode(value)))
    }

    @Test fun lyricsFromAnOlderVersionHaveNoBorrowedTimes() {
        val old = """{"name":"Song","artist":"Artist","album":"Album","romanized":[{"text":"sora","startTimeMs":0,"endTimeMs":900}]}"""
        val value = LanPresentationCodec.decode(old.toByteArray())
        assertEquals(listOf(LanSharedLyricLine("sora", 0, 900)), value.romanized)
        assertFalse(value.romanized.single().borrowsTime)
        assertFalse(LanPresentationCodec.encode(value).toString(Charsets.UTF_8).contains("borrowsTime"))
    }

    @Test fun malformedTimingsAndOversizedResourceAreRejected() {
        for (value in listOf(
            LanSharedPresentation("Title", "Artist", "Album", lyrics = listOf(LanSharedLyricLine("bad", 500, 10))),
            LanSharedPresentation("Title", "Artist", "Album", cover = LanFileResource("bad", "a".repeat(64), 1, "image/png")))) {
            try { LanPresentationCodec.decode(LanPresentationCodec.encode(value)); fail("Accepted invalid metadata") }
            catch (_: IllegalStateException) { }
        }
    }
}
