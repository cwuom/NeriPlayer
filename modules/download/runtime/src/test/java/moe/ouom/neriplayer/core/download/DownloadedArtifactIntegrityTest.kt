package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey

import moe.ouom.neriplayer.data.model.download.DownloadedArtifactIntegrityIssue
import moe.ouom.neriplayer.data.model.download.DownloadedArtifactReferenceState
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.core.download.policy.verifyDownloadedArtifactIntegrity
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.buildSongFromDurableMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

class DownloadedArtifactIntegrityTest {
    @Test
    fun `durable Netease recovery preserves display album for final verification`() {
        val original = remoteSong().copy(
            id = 1_334_398_712L,
            name = "メリーメリー",
            album = "rye",
            audioId = "1334398712",
            mediaUri = null
        )
        val metadata = completeMetadata(original).copy(subtitle = "译名")
        val audio = StoredEntry(
            name = "メリーメリー - 鹿乃 - rye - netease.mp3" +
                ".npdl_pending.recovery.pending",
            reference = "content://downloads/audio/merimerry.mp3",
            mediaUri = "content://downloads/audio/merimerry.mp3",
            localFilePath = null,
            sizeBytes = 4_096L,
            lastModifiedMs = 1L
        )

        val recovered = requireNotNull(
            buildSongFromDurableMetadata(audio, metadata)
        )
        val result = verifyDownloadedArtifactIntegrity(
            song = recovered,
            metadata = metadata,
            references = readableReferences(),
            expectCover = true,
            expectOriginalLyric = true,
            expectTranslatedLyric = true,
            expectRomanizedLyric = true
        )

        assertEquals("rye", recovered.album)
        assertEquals("译名", recovered.subtitle)
        assertEquals(metadata.stableKey, recovered.stableKey())
        assertTrue(result.issues.toString(), result.isValid)
    }

    @Test
    fun `publication uses persisted verified duration and still rejects changed audio`() {
        val song = remoteSong().copy(durationMs = 200869L)
        val metadata = completeMetadata(song).copy(verifiedAudioDurationMs = 195696L)
        val reloaded = moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
            .downloadedAudioMetadataFromJsonObject(
                moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
                    .downloadedAudioMetadataToJson(metadata)
            )
        val result = verifyDownloadedArtifactIntegrity(song, reloaded,
            readableReferences().copy(audioDurationMs = 195696L), true, true, true, true)
        assertTrue(result.issues.toString(), result.isValid)
        val changed = verifyDownloadedArtifactIntegrity(song, reloaded,
            readableReferences().copy(audioDurationMs = 150000L), true, true, true, true)
        assertTrue(DownloadedArtifactIntegrityIssue.AUDIO_DURATION_MISMATCH in changed.issues)
        val legacy = verifyDownloadedArtifactIntegrity(song, metadata.copy(verifiedAudioDurationMs = null),
            readableReferences().copy(audioDurationMs = 195696L), true, true, true, true)
        assertTrue(DownloadedArtifactIntegrityIssue.AUDIO_DURATION_MISMATCH in legacy.issues)
    }

    @Test
    fun `source without artist does not require an invented artist`() {
        val song = remoteSong().copy(artist = "")
        val result = verifyDownloadedArtifactIntegrity(
            song = song,
            metadata = completeMetadata(song).copy(artist = ""),
            references = readableReferences(),
            expectCover = true,
            expectOriginalLyric = true,
            expectTranslatedLyric = true,
            expectRomanizedLyric = true
        )
        assertTrue(result.issues.toString(), result.isValid)
    }

    @Test
    fun `known source artist remains required`() {
        val song = remoteSong()
        val result = verifyDownloadedArtifactIntegrity(
            song = song,
            metadata = completeMetadata(song).copy(artist = ""),
            references = readableReferences(),
            expectCover = true,
            expectOriginalLyric = true,
            expectTranslatedLyric = true,
            expectRomanizedLyric = true
        )
        assertEquals(setOf(DownloadedArtifactIntegrityIssue.ARTIST_MISSING), result.issues)
    }

    @Test
    fun `complete downloaded artifacts pass integrity verification`() {
        val song = remoteSong()
        val metadata = completeMetadata(song)

        val result = verifyDownloadedArtifactIntegrity(
            song = song,
            metadata = metadata,
            references = readableReferences(),
            expectCover = true,
            expectOriginalLyric = true,
            expectTranslatedLyric = true,
            expectRomanizedLyric = true
        )

        assertTrue(result.isValid)
        assertTrue(result.issues.isEmpty())
    }

    @Test
    fun `complete artifacts pass pre-finalization verification`() {
        val song = remoteSong()
        val result = verifyDownloadedArtifactIntegrity(
            song = song,
            metadata = completeMetadata(song).copy(downloadFinalized = false),
            references = readableReferences(),
            expectCover = true,
            expectOriginalLyric = true,
            expectTranslatedLyric = true,
            expectRomanizedLyric = true,
            requireFinalizedMetadata = false
        )

        assertTrue(result.isValid)
        assertTrue(result.issues.isEmpty())
    }

    @Test
    fun `missing expected cover is rejected`() {
        val song = remoteSong()
        val result = verifyDownloadedArtifactIntegrity(
            song = song,
            metadata = completeMetadata(song).copy(coverPath = null),
            references = readableReferences().copy(coverReadable = false),
            expectCover = true,
            expectOriginalLyric = true,
            expectTranslatedLyric = true,
            expectRomanizedLyric = true
        )

        assertEquals(
            setOf(DownloadedArtifactIntegrityIssue.COVER_REFERENCE_MISSING),
            result.issues
        )
    }

    @Test
    fun `missing translated and romanized files are rejected independently`() {
        val song = remoteSong()
        val result = verifyDownloadedArtifactIntegrity(
            song = song,
            metadata = completeMetadata(song),
            references = readableReferences().copy(
                translatedLyricReadable = false,
                romanizedLyricReadable = false
            ),
            expectCover = true,
            expectOriginalLyric = true,
            expectTranslatedLyric = true,
            expectRomanizedLyric = true
        )

        assertEquals(
            setOf(
                DownloadedArtifactIntegrityIssue.TRANSLATED_LYRIC_REFERENCE_UNREADABLE,
                DownloadedArtifactIntegrityIssue.ROMANIZED_LYRIC_REFERENCE_UNREADABLE
            ),
            result.issues
        )
    }

    @Test
    fun `unavailable final audio duration is rejected when the source duration is known`() {
        val song = remoteSong()

        val result = verifyDownloadedArtifactIntegrity(
            song = song,
            metadata = completeMetadata(song),
            references = readableReferences().copy(audioDurationMs = null),
            expectCover = true,
            expectOriginalLyric = true,
            expectTranslatedLyric = true,
            expectRomanizedLyric = true
        )

        assertEquals(
            setOf(DownloadedArtifactIntegrityIssue.AUDIO_DURATION_UNAVAILABLE),
            result.issues
        )
    }

    @Test
    fun `truncated final audio duration is rejected`() {
        val song = remoteSong()

        val result = verifyDownloadedArtifactIntegrity(
            song = song,
            metadata = completeMetadata(song),
            references = readableReferences().copy(audioDurationMs = song.durationMs - 5_000L),
            expectCover = true,
            expectOriginalLyric = true,
            expectTranslatedLyric = true,
            expectRomanizedLyric = true
        )

        assertEquals(
            setOf(DownloadedArtifactIntegrityIssue.AUDIO_DURATION_MISMATCH),
            result.issues
        )
    }

    @Test
    fun `remote identity fields are part of the integrity contract`() {
        val song = remoteSong()
        val result = verifyDownloadedArtifactIntegrity(
            song = song,
            metadata = completeMetadata(song).copy(audioId = "different"),
            references = readableReferences(),
            expectCover = true,
            expectOriginalLyric = true,
            expectTranslatedLyric = true,
            expectRomanizedLyric = true
        )

        assertTrue(
            DownloadedArtifactIntegrityIssue.AUDIO_ID_MISMATCH in result.issues
        )
    }

    @Test
    fun `artifacts without a source are optional`() {
        val song = remoteSong().copy(
            coverUrl = null,
            matchedLyric = null,
            matchedTranslatedLyric = null,
            matchedRomanizedLyric = null
        )
        val metadata = completeMetadata(song).copy(
            coverUrl = null,
            coverPath = null,
            lyricPath = null,
            translatedLyricPath = null,
            romanizedLyricPath = null
        )

        val result = verifyDownloadedArtifactIntegrity(
            song = song,
            metadata = metadata,
            references = readableReferences().copy(
                coverReadable = false,
                originalLyricReadable = false,
                translatedLyricReadable = false,
                romanizedLyricReadable = false
            ),
            expectCover = false,
            expectOriginalLyric = false,
            expectTranslatedLyric = false,
            expectRomanizedLyric = false
        )

        assertTrue(result.isValid)
    }

    @Test
    fun `catalog fallback album is not an integrity requirement but a real album is`() {
        listOf("本地文件", "Local Files", "__local_files__").forEach { placeholder ->
            val song = remoteSong().copy(album = placeholder)
            val result = verifyDownloadedArtifactIntegrity(
                song = song,
                metadata = completeMetadata(song).copy(album = null),
                references = readableReferences(),
                expectCover = true,
                expectOriginalLyric = true,
                expectTranslatedLyric = true,
                expectRomanizedLyric = true
            )
            assertFalse("album=$placeholder ${result.issues}", DownloadedArtifactIntegrityIssue.ALBUM_MISMATCH in result.issues)
        }
        val real = remoteSong().copy(album = "Parklife")
        val mismatch = verifyDownloadedArtifactIntegrity(
            song = real,
            metadata = completeMetadata(real).copy(album = null),
            references = readableReferences(),
            expectCover = true,
            expectOriginalLyric = true,
            expectTranslatedLyric = true,
            expectRomanizedLyric = true
        )
        assertTrue(DownloadedArtifactIntegrityIssue.ALBUM_MISMATCH in mismatch.issues)
    }

    private fun remoteSong(): SongItem {
        return SongItem(
            id = 42L,
            name = "Song",
            artist = "Artist",
            album = "netease",
            albumId = 7L,
            durationMs = 180_000L,
            coverUrl = "https://example.com/cover.jpg",
            mediaUri = "https://example.com/audio.mp3",
            matchedLyric = "[00:01.00]original",
            matchedTranslatedLyric = "[00:01.00]translation",
            matchedRomanizedLyric = "[00:01.00]romanized",
            channelId = "netease",
            audioId = "42",
            subAudioId = "standard",
            playlistContextId = "playlist"
        )
    }

    private fun completeMetadata(song: SongItem): DownloadedAudioMetadata {
        val identity = song.identity()
        return DownloadedAudioMetadata(
            stableKey = song.stableKey(),
            songId = song.id,
            identityAlbum = identity.album,
            album = song.album,
            name = song.name,
            artist = song.artist,
            coverUrl = song.coverUrl,
            mediaUri = identity.mediaUri ?: song.mediaUri,
            channelId = song.channelId,
            audioId = song.audioId,
            subAudioId = song.subAudioId,
            playlistContextId = song.playlistContextId,
            coverPath = "content://covers/song.jpg",
            lyricPath = "content://lyrics/song.lrc",
            translatedLyricPath = "content://lyrics/song_trans.lrc",
            romanizedLyricPath = "content://lyrics/song_roma.lrc",
            durationMs = song.durationMs,
            downloadFinalized = true,
            metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED
        )
    }

    private fun readableReferences(): DownloadedArtifactReferenceState {
        return DownloadedArtifactReferenceState(
            audioReadable = true,
            audioDurationMs = 180_000L,
            coverReadable = true,
            originalLyricReadable = true,
            translatedLyricReadable = true,
            romanizedLyricReadable = true
        )
    }
}
