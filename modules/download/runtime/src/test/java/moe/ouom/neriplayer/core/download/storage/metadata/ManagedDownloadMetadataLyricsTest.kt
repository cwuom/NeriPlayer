package moe.ouom.neriplayer.core.download.storage.metadata

import moe.ouom.neriplayer.core.download.catalog.deserializeDownloadedSongsCatalog
import moe.ouom.neriplayer.core.download.catalog.serializeDownloadedSongsCatalog
import moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.ManagedDownloadRestorableMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ManagedDownloadMetadataLyricsTest {
    private val lyric = "[00:01.00]下载歌曲的歌词\n".repeat(20)

    @Test
    fun `metadata files and the catalog keep one string for the same lyric`() {
        val metadata = DownloadedAudioMetadata(
            stableKey = "key",
            matchedLyric = lyric, matchedTranslatedLyric = lyric, matchedRomanizedLyric = lyric,
            originalLyric = lyric, originalTranslatedLyric = lyric, originalRomanizedLyric = lyric
        )
        val raw = ManagedDownloadStorageJsonCodec.downloadedAudioMetadataToJson(metadata).toString()
        val decoded = List(2) {
            requireNotNull(ManagedDownloadMetadataCodec.parseDownloadedAudioMetadataJson(raw))
        }
        val song = DownloadedSong(
            id = 1L, name = "Song", artist = "Artist", album = "Album", filePath = "/music/song.mp3",
            fileSize = 1L, downloadTime = 1L,
            matchedLyric = lyric, matchedTranslatedLyric = lyric, matchedRomanizedLyric = lyric,
            originalLyric = lyric, originalTranslatedLyric = lyric, originalRomanizedLyric = lyric
        )
        val catalog = requireNotNull(
            deserializeDownloadedSongsCatalog(
                serializeDownloadedSongsCatalog("root", listOf(song), includeOriginalLyrics = true),
                "root",
                includeOriginalLyrics = true
            )
        )

        val expected = decoded.first().matchedLyric
        assertEquals(lyric, expected)
        (decoded.flatMap(::lyricsOf) + catalog.flatMap(::lyricsOf)).forEach { assertSame(expected, it) }
    }

    @Test
    fun `dropping lyric contents keeps every other field`() {
        val expected = DownloadedAudioMetadata(
            stableKey = "key", operationId = "operation", audioFileName = "song.mp3",
            artifactState = "COMMITTED", downloadFinalized = true,
            metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED,
            coverPath = "cover", lyricPath = "lyric", translatedLyricPath = "translated",
            romanizedLyricPath = "romanized"
        )
        val loaded = expected.copy(
            matchedLyric = lyric, matchedTranslatedLyric = lyric, matchedRomanizedLyric = lyric,
            originalLyric = lyric, originalTranslatedLyric = lyric, originalRomanizedLyric = lyric,
            restorableMetadata = ManagedDownloadRestorableMetadata(
                sourceStableKey = "key",
                baseline = ManagedDownloadRestorableMetadata.Baseline(originalLyric = lyric),
                overrides = ManagedDownloadRestorableMetadata.Overrides(originalLyric = lyric)
            )
        )

        assertEquals(expected, loaded.withoutLyricContents())
    }

    private fun lyricsOf(metadata: DownloadedAudioMetadata): List<String?> {
        val restorable = requireNotNull(metadata.restorableMetadata)
        return listOf(
            metadata.matchedLyric, metadata.matchedTranslatedLyric, metadata.matchedRomanizedLyric,
            metadata.originalLyric, metadata.originalTranslatedLyric, metadata.originalRomanizedLyric,
            restorable.baseline.originalLyric, restorable.baseline.translatedLyric,
            restorable.baseline.romanizedLyric, restorable.overrides.originalLyric,
            restorable.overrides.translatedLyric, restorable.overrides.romanizedLyric
        )
    }

    private fun lyricsOf(song: DownloadedSong): List<String?> = listOf(
        song.matchedLyric, song.matchedTranslatedLyric, song.matchedRomanizedLyric,
        song.originalLyric, song.originalTranslatedLyric, song.originalRomanizedLyric
    )
}
