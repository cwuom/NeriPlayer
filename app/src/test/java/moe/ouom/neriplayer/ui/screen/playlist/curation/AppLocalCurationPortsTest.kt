package moe.ouom.neriplayer.ui.screen.playlist.curation

import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricTimelineFit
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLocalCurationPortsTest {

    @Test
    fun `another authorization round runs only while the pending count keeps shrinking`() {
        assertTrue(writeAccessMadeProgress(Int.MAX_VALUE, 5))
        assertTrue(writeAccessMadeProgress(5, 2))
        assertFalse(writeAccessMadeProgress(2, 2))
        assertFalse(writeAccessMadeProgress(2, 3))
    }

    @Test
    fun `write outcomes map to the precise failure kind`() {
        val success = LocalMediaMetadataWriteOutcome.SUCCESS
        val failed = LocalMediaMetadataWriteOutcome.FAILED

        assertNull(localCurationFailureFor(success, writesLyrics = true, writesCover = true))
        assertEquals(LocalCurationFailure.FILE_WRITE, localCurationFailureFor(failed, writesLyrics = true, writesCover = true))
        assertEquals(LocalCurationFailure.LYRICS_WRITE, localCurationFailureFor(failed, true, false))
        assertEquals(LocalCurationFailure.COVER_WRITE, localCurationFailureFor(failed, false, true))
    }

    @Test
    fun `embedding clears stale translations for new lyrics and leaves untouched parts null`() {
        val online = localSongAssetEmbedding(lyric(), coverReference = null)
        assertEquals("[00:01.00]line", online.lyrics)
        assertEquals("", online.translatedLyrics)
        assertEquals("", online.romanizedLyrics)
        assertTrue(online.userEditedLyrics)
        assertFalse(online.writesCover)

        val existing = localSongAssetEmbedding(lyric(origin = LocalCurationLyricOrigin.EXISTING), "file:///c.jpg")
        assertFalse(existing.userEditedLyrics)
        assertTrue(existing.writesCover)

        val coverOnly = localSongAssetEmbedding(null, "file:///c.jpg")
        assertNull(coverOnly.lyrics)
        assertNull(coverOnly.translatedLyrics)
        assertFalse(coverOnly.writesLyrics)
    }

    @Test
    fun `online lyrics replace provenance only when the platform can be recorded`() {
        val cloud = localSongAssetEmbedding(lyric().copy(candidateId = "1234"), coverReference = null)
        assertEquals(MusicPlatform.CLOUD_MUSIC, cloud.matchedLyricSource)
        assertEquals("1234", cloud.matchedSongId)

        val qq = localSongAssetEmbedding(
            lyric().copy(source = EditableLyricMatchSource.QQ_MUSIC, candidateId = "mid"),
            coverReference = null
        )
        assertEquals(MusicPlatform.QQ_MUSIC, qq.matchedLyricSource)

        val kugou = localSongAssetEmbedding(
            lyric().copy(source = EditableLyricMatchSource.KUGOU, candidateId = "hash"),
            coverReference = null
        )
        assertTrue(kugou.replacesLyricProvenance)
        assertNull(kugou.matchedLyricSource)

        val existing = localSongAssetEmbedding(
            lyric(origin = LocalCurationLyricOrigin.EXISTING).copy(candidateId = "1234"),
            coverReference = null
        )
        assertFalse(existing.replacesLyricProvenance)
        assertNull(existing.matchedLyricSource)
        assertNull(existing.matchedSongId)
    }

    @Test
    fun `stored enum names fall back to defaults when unknown`() {
        assertEquals(
            LocalCurationLyricMode.REMATCH_ALL,
            enumValueOrDefault("REMATCH_ALL", LocalCurationLyricMode.FILL_MISSING)
        )
        assertEquals(
            LocalCurationLyricMode.FILL_MISSING,
            enumValueOrDefault("REMOVED_MODE", LocalCurationLyricMode.FILL_MISSING)
        )
        assertEquals(LocalCurationCoverMode.SKIP, enumValueOrDefault(null, LocalCurationCoverMode.SKIP))
    }

    private fun lyric(
        origin: LocalCurationLyricOrigin = LocalCurationLyricOrigin.ONLINE,
        confidence: EditableLyricMatchConfidence = EditableLyricMatchConfidence.HIGH,
        fit: EditableLyricTimelineFit = EditableLyricTimelineFit.UNKNOWN,
        lyrics: String = "[00:01.00]line",
        translated: String? = null
    ) = LocalCurationLyricProposal(
        lyrics = lyrics,
        translatedLyrics = translated,
        romanizedLyrics = null,
        origin = origin,
        source = EditableLyricMatchSource.CLOUD_MUSIC,
        matchedTitle = "Song",
        matchedArtist = "Artist",
        confidence = confidence,
        timelineFit = fit,
        hasWordTiming = false
    )
}
