package moe.ouom.neriplayer.core.player.download.playback

import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.sourceFamilyFile
import moe.ouom.neriplayer.data.identity.stableKey
import java.io.File
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.downloadManagerWorkflowBody
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.emptyDownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry

/** 锁定刚提交音频的别名替换和精确引用优先级 */
class AudioDownloadManagerPlaybackRaceTest {
    @Test
    fun `task clear keeps a published formal reference playable while an orphan blocks cleanup`() {
        val published = "content://downloads/tree/music/document/music%2FSong.mp3"
        assertTrue(shouldAllowPublishedAudioDuringTaskClear(
            cancelled = true,
            taskProgressClearActive = true,
            reference = published,
            publishedReferences = listOf(published)
        ))
        assertFalse(shouldAllowPublishedAudioDuringTaskClear(
            cancelled = true,
            taskProgressClearActive = false,
            reference = published,
            publishedReferences = listOf(published)
        ))
        assertFalse(shouldAllowPublishedAudioDuringTaskClear(
            cancelled = true,
            taskProgressClearActive = true,
            reference = "content://downloads/tree/music/document/music%2F.tmp%2FSong.mp3.npdl_pending.op.pending",
            publishedReferences = listOf(published)
        ))
        assertFalse(shouldAllowPublishedAudioDuringTaskClear(
            cancelled = true,
            taskProgressClearActive = true,
            reference = "content://downloads/tree/music/document/music%2FOther.mp3",
            publishedReferences = listOf(published)
        ))
    }

    @Test
    fun `replacing a completed reference removes aliases from the previous audio`() {
        val suffix = System.nanoTime().toString()
        val oldPath = "/downloads/old-$suffix.mp3"
        val newPath = "/downloads/new-$suffix.mp3"
        val oldAudio = storedEntry(oldPath)
        val newAudio = storedEntry(newPath)
        val oldSong = localSong(oldPath)
        val newSong = localSong(newPath)
        val songKey = "alias-replacement-$suffix"

        AudioDownloadManager.completedAudioReferenceRegistry.releaseCompletedAudioReference(songKey)
        AudioDownloadManager.references.rememberCompletedAudioReference(songKey, oldAudio)
        AudioDownloadManager.references.rememberCompletedAudioReference(songKey, newAudio)

        assertNull(AudioDownloadManager.completedAudioReferenceRegistry.peekCompletedAudioReference(oldSong))
        assertEquals(newAudio, AudioDownloadManager.completedAudioReferenceRegistry.peekCompletedAudioReference(newSong))

        AudioDownloadManager.completedAudioReferenceRegistry.releaseCompletedAudioReference(songKey)
    }

    @Test
    fun `completed audio is reachable through source and legacy identity aliases`() {
        val suffix = System.nanoTime().toString()
        val audio = storedEntry("/downloads/alias-$suffix.mp3")
        val sourceSong = SongItem(
            id = 42L,
            name = "Song",
            artist = "Artist",
            album = "Netease",
            albumId = 0L,
            durationMs = 1_000L,
            coverUrl = null,
            channelId = "netease",
            audioId = "42"
        )
        val queuedSong = sourceSong.copy(
            mediaUri = "content://old-tree/$suffix",
            localFilePath = audio.localFilePath,
            sourceStableKey = sourceSong.stableKey()
        )

        AudioDownloadManager.references.rememberCompletedAudioReference(sourceSong, audio)
        assertEquals(audio, AudioDownloadManager.completedAudioReferenceRegistry.peekCompletedAudioReference(queuedSong))
        assertEquals(
            audio,
            AudioDownloadManager.completedAudioReferenceRegistry.peekCompletedAudioReferenceByRawReference(audio.reference)
        )
        assertEquals(
            audio,
            AudioDownloadManager.completedAudioReferenceRegistry.peekCompletedAudioReferenceByRawReference(audio.mediaUri)
        )
        AudioDownloadManager.completedAudioReferenceRegistry.releaseCompletedAudioReference(sourceSong.stableKey())
    }

    @Test
    fun `completed audio is reachable when the queue temporarily exposes a local shaped song`() {
        val suffix = System.nanoTime().toString()
        val audio = storedEntry("/downloads/local-shaped-$suffix.mp3")
        val sourceSong = SongItem(
            id = 84L,
            name = "Song",
            artist = "Artist",
            album = "Netease",
            albumId = 0L,
            durationMs = 1_000L,
            coverUrl = null,
            channelId = "netease",
            audioId = "84"
        )
        val localShapedSong = sourceSong.copy(
            mediaUri = "content://stale-tree/$suffix",
            sourceStableKey = null
        )

        AudioDownloadManager.references.rememberCompletedAudioReference(sourceSong, audio)

        assertEquals(audio, AudioDownloadManager.completedAudioReferenceRegistry.peekCompletedAudioReference(localShapedSong))

        AudioDownloadManager.completedAudioReferenceRegistry.releaseCompletedAudioReference(sourceSong.stableKey())
    }

    @Test
    fun `pending audio uses pending metadata when formal metadata has the same name`() {
        val audio = StoredEntry(
            name = "Song.flac.npdl_pending",
            reference = "content://provider/pending/Song.flac.npdl_pending",
            mediaUri = "content://provider/pending/Song.flac.npdl_pending",
            localFilePath = null,
            sizeBytes = 10L,
            lastModifiedMs = 2L
        )
        val formalMetadata = DownloadedAudioMetadata(
            stableKey = "1|netease|",
            downloadFinalized = true
        )
        val pendingMetadata = formalMetadata.copy(
            stableKey = "2|netease|",
            downloadFinalized = false,
            artifactState = "CORE_COMMITTED"
        )
        val snapshot = emptyDownloadLibrarySnapshot().copy(
            metadataByAudioName = mapOf("Song.flac" to formalMetadata),
            pendingMetadataByAudioName = mapOf("Song.flac" to pendingMetadata)
        )

        assertEquals(
            pendingMetadata,
            metadataForAudioEntry(snapshot, audio)
        )
    }

    @Test
    fun `incomplete lookup checks the exact reference before song identity fallback`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/playback/" +
                "AudioDownloadPlaybackCoordinator.kt"
        ).readText()
        val body = methodBody(source, "isManagedReferenceExplicitlyIncomplete")
        val exactIndex = body.indexOf("val exactAudio")
        val identityIndex = body.indexOf("ManagedDownloadStorage.findDownloadedAudio(snapshot, song)")

        assertTrue(exactIndex >= 0)
        assertTrue(identityIndex > exactIndex)
        assertTrue(body.contains("snapshot.pendingAudioEntries.firstOrNull(::matchesReference)"))
    }

    @Test
    fun `finalization uses the SongItem alias bridge`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val body = downloadManagerWorkflowBody(source, "finalizeCompletedDownload")

        assertTrue(body.contains("peekCompletedAudioReference(song)"))
    }

    @Test
    fun `recent bridge bypasses synchronous provider inspection`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/playback/" +
                "AudioDownloadPlaybackCoordinator.kt"
        ).readText()
        val body = methodBody(source, "resolveRecentlyCommittedAudioReference")

        assertTrue(body.contains("peekCompletedAudioReferenceByRawReference"))
        assertTrue(body.contains("shouldUseCompletedAudioReferenceDirectly"))
        assertTrue(body.contains("GlobalDownloadManager.scanLocalFiles"))
        assertFalse(body.contains("ManagedDownloadReferenceLookup.inspect"))
    }

    @Test
    fun `missing managed reference forces one fresh root rebind`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/playback/" +
                "AudioDownloadPlaybackCoordinator.kt"
        ).readText()
        val body = methodBody(source, "resolvePermittedLocalPlayback")

        assertTrue(body.contains("forceResolveManagedPlaybackAfterMissing"))
        assertTrue(body.contains("rawEvidence == ManagedDownloadReferenceLookup.Result.Missing"))
        assertTrue(source.contains("forceRefresh = true"))
        assertTrue(source.contains("MANAGED_PLAYBACK_REBIND_COOLDOWN_MS"))
        assertTrue(body.contains("ManagedDownloadDirectoryMutationFence.isActive"))
        assertTrue(body.contains("ManagedDownloadDirectoryMutationFence.awaitOpen"))
    }

    @Test
    fun `completed bridge is invalidated when managed root generation changes`() {
        assertFalse(
            shouldInvalidateCompletedAudioReferenceForRoot(
                referenceRootGeneration = 4L,
                currentRootGeneration = 4L
            )
        )
        assertTrue(
            shouldInvalidateCompletedAudioReferenceForRoot(
                referenceRootGeneration = 4L,
                currentRootGeneration = 5L
            )
        )
    }

    @Test
    fun `completed bridge rejects private file after switching to saf`() {
        assertTrue(
            shouldDiscardCompletedReferenceForConfiguredSaf(
                reference = "file:///storage/emulated/0/Android/data/app/files/song.mp3",
                configuredDirectoryUri =
                    "content://com.android.externalstorage.documents/tree/primary%3AMusic"
            )
        )
        assertTrue(
            shouldDiscardCompletedReferenceForConfiguredSaf(
                reference = "/storage/emulated/0/Android/data/app/files/song.mp3",
                configuredDirectoryUri =
                    "content://com.android.externalstorage.documents/tree/primary%3AMusic"
            )
        )
    }

    @Test
    fun `completed bridge keeps current saf document and rejects another tree`() {
        val currentRoot =
            "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        assertFalse(
            shouldDiscardCompletedReferenceForConfiguredSaf(
                reference =
                    "content://com.android.externalstorage.documents/document/" +
                        "primary%3AMusic%2Fsong.mp3",
                configuredDirectoryUri = currentRoot
            )
        )
        assertTrue(
            shouldDiscardCompletedReferenceForConfiguredSaf(
                reference =
                    "content://com.android.externalstorage.documents/tree/primary%3AOther" +
                        "/document/primary%3AOther%2Fsong.mp3",
                configuredDirectoryUri = currentRoot
            )
        )
    }

    @Test
    fun `managed aliases prefer current saf over stale private path`() {
        val currentRoot =
            "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        val currentDocument =
            "content://com.android.externalstorage.documents/document/" +
                "primary%3AMusic%2FSong.flac"

        assertEquals(
            currentDocument,
            selectManagedPlaybackReferenceForConfiguredSaf(
                references = listOf(
                    "/storage/emulated/0/Android/data/app/files/Song.flac",
                    currentDocument
                ),
                configuredDirectoryUri = currentRoot
            )
        )
        assertNull(
            selectManagedPlaybackReferenceForConfiguredSaf(
                references = listOf(
                    "/storage/emulated/0/Android/data/app/files/Song.flac",
                    "file:///storage/emulated/0/Android/data/app/files/Song.flac"
                ),
                configuredDirectoryUri = currentRoot
            )
        )
    }

    @Test
    fun `raw managed playback source filters references from a previous saf root`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/playback/" +
                "AudioDownloadPlaybackCoordinator.kt"
        ).readText()
        val body = methodBody(source, "resolvePermittedLocalPlayback")

        assertTrue(body.contains("rawReferenceCompatible"))
        assertTrue(body.contains("isManagedPlaybackReferenceCompatibleWithConfiguredSaf"))
        assertTrue(
            body.indexOf("rawReferenceCompatible") <
                body.indexOf("ManagedDownloadReferenceLookup.inspect")
        )
    }

    @Test
    fun `completed bridge does not reject when no saf root is configured`() {
        assertFalse(
            shouldDiscardCompletedReferenceForConfiguredSaf(
                reference = "file:///storage/emulated/0/Music/song.mp3",
                configuredDirectoryUri = null
            )
        )
    }

    @Test
    fun `managed playback waits for an active directory mutation`() {
        assertTrue(
            shouldWaitForManagedPlaybackDirectoryMutation(
                isManagedDownload = true,
                mutationActive = true
            )
        )
        assertFalse(
            shouldWaitForManagedPlaybackDirectoryMutation(
                isManagedDownload = true,
                mutationActive = false
            )
        )
        assertFalse(
            shouldWaitForManagedPlaybackDirectoryMutation(
                isManagedDownload = false,
                mutationActive = true
            )
        )
    }

    @Test
    fun `synchronous playback lookup consults the fast directory mutation gate`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/playback/" +
                "AudioDownloadPlaybackCoordinator.kt"
        ).readText()
        val body = methodBody(source, "getLocalPlaybackUri")

        assertTrue(body.contains("ManagedDownloadDirectoryMutationFence.isActiveFast"))
        assertTrue(body.contains("shouldWaitForManagedPlaybackDirectoryMutation"))
    }

    @Test
    fun `explicit local playback invalidation removes every song and URI alias`() {
        val suffix = System.nanoTime().toString()
        val path = "/downloads/invalidate-$suffix.mp3"
        val audio = storedEntry(path)
        val sourceSong = SongItem(
            id = 731L,
            name = "Song",
            artist = "Artist",
            album = "Netease",
            albumId = 0L,
            durationMs = 1_000L,
            coverUrl = null,
            channelId = "netease",
            audioId = "731"
        )
        val queueSong = sourceSong.copy(
            localFilePath = path,
            mediaUri = audio.mediaUri,
            sourceStableKey = sourceSong.stableKey()
        )

        AudioDownloadManager.references.rememberCompletedAudioReference(sourceSong, audio)
        AudioDownloadManager.completedAudioReferenceRegistry.invalidateCompletedAudioReference(queueSong)

        assertNull(AudioDownloadManager.completedAudioReferenceRegistry.peekCompletedAudioReference(sourceSong))
        assertNull(AudioDownloadManager.completedAudioReferenceRegistry.peekCompletedAudioReferenceByRawReference(path))
    }

    private fun storedEntry(path: String): StoredEntry {
        return StoredEntry(
            name = File(path).name,
            reference = path,
            mediaUri = "file://$path",
            localFilePath = path,
            sizeBytes = 1L,
            lastModifiedMs = 1L
        )
    }

    private fun localSong(path: String): SongItem {
        return SongItem(
            id = 0L,
            name = File(path).nameWithoutExtension,
            artist = "artist",
            album = "__local_files__",
            albumId = 0L,
            durationMs = 1L,
            coverUrl = null,
            mediaUri = "file://$path",
            localFilePath = path
        )
    }

    private fun methodBody(source: String, methodName: String): String =
        moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody(
            source = source,
            methodName = methodName
        )
}
