package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.policy.shouldApplyDownloadedPlaybackRequest
import moe.ouom.neriplayer.core.download.policy.shouldTrustDirectPresentDownloadedSongReference
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.emptyDownloadLibrarySnapshot

/** 锁定下载 catalog 与异步扫描之间的发布顺序 */
class GlobalDownloadManagerCatalogRaceTest {
    @Test
    fun `formal present audio remains usable while snapshot is incomplete`() {
        val reference = "content://provider/downloads/Song.flac"
        val audio = StoredEntry(
            name = "Song.flac",
            reference = reference,
            mediaUri = reference,
            localFilePath = null,
            sizeBytes = 1L,
            lastModifiedMs = 1L
        )
        val staleSnapshot = emptyDownloadLibrarySnapshot().copy(
            rootEntriesComplete = false,
            audioEntries = listOf(audio),
            audioEntriesByLookupKey = mapOf(reference to audio),
            metadataByAudioName = mapOf(
                audio.name to DownloadedAudioMetadata(
                    downloadFinalized = false,
                    artifactState = "REPAIR_REQUIRED"
                )
            )
        )

        assertTrue(
            shouldTrustDirectPresentDownloadedSongReference(
                reference = reference,
                evidence = ManagedDownloadReferenceLookup.Result.Present,
                snapshot = null,
                cachedAudio = null,
                recordedSizeBytes = 1L,
                observedSizeBytes = 1L
            )
        )
        assertTrue(
            shouldTrustDirectPresentDownloadedSongReference(
                reference = reference,
                evidence = ManagedDownloadReferenceLookup.Result.Present,
                snapshot = staleSnapshot,
                cachedAudio = audio,
                recordedSizeBytes = 1L,
                observedSizeBytes = 1L
            )
        )
        assertFalse(
            shouldTrustDirectPresentDownloadedSongReference(
                reference = "$reference.npdl_pending",
                evidence = ManagedDownloadReferenceLookup.Result.Present,
                snapshot = null,
                cachedAudio = null
            )
        )
        assertFalse(
            shouldTrustDirectPresentDownloadedSongReference(
                reference = reference,
                evidence = ManagedDownloadReferenceLookup.Result.Missing,
                snapshot = staleSnapshot,
                cachedAudio = audio
            )
        )
    }

    @Test
    fun `downloaded playback request accepts only the latest generation`() {
        assertTrue(shouldApplyDownloadedPlaybackRequest(7L, 7L))
        assertFalse(shouldApplyDownloadedPlaybackRequest(6L, 7L))
        assertFalse(shouldApplyDownloadedPlaybackRequest(8L, 7L))
    }
}
