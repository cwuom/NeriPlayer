package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotIndex
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

/**
 * 固定启动交接行为，避免缓慢的 SAF 恢复阻塞首次目录发布
 */
class GlobalDownloadManagerStartupArtifactRecoveryContractTest {
    @Test
    fun `orphan pending metadata cannot index a same-name formal audio`() {
        val audio = StoredEntry(
            name = "song.mp3",
            reference = "content://downloads/audio/song.mp3",
            mediaUri = "content://downloads/audio/song.mp3",
            localFilePath = null,
            sizeBytes = 128L,
            lastModifiedMs = 1L
        )
        val pendingMetadataEntry = StoredEntry(
            name = "song.mp3.npmeta.pending.json",
            reference = "content://downloads/audio/song.mp3.npmeta.pending.json",
            mediaUri = "content://downloads/audio/song.mp3.npmeta.pending.json",
            localFilePath = null,
            sizeBytes = 32L,
            lastModifiedMs = 1L
        )
        val pendingMetadata = DownloadedAudioMetadata(
            stableKey = "netease:new",
            operationId = "operation-new",
            audioFileName = "song.mp3",
            downloadFinalized = false,
            artifactState = "COMMITTING"
        )

        val snapshot = ManagedDownloadSnapshotIndex.compose(
            audioEntries = listOf(audio),
            metadataEntries = listOf(pendingMetadataEntry),
            metadataByAudioName = mapOf(audio.name to pendingMetadata),
            coverEntries = emptyList(),
            lyricEntries = emptyList(),
            pendingMetadataByAudioName = mapOf(audio.name to pendingMetadata)
        )

        assertTrue(snapshot.metadataEntriesByAudioName.isEmpty())
        assertTrue(snapshot.audioEntriesWithoutMetadata.contains(audio))
        assertTrue(snapshot.audioEntriesByStableKey.isEmpty())
    }
}
