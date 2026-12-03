package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.data.identity.stableKey
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.testing.awaitProcessDeathAtSeedCheckpoint
import com.kyant.taglib.TagLib
import java.io.File
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.artifact.DownloadCorePublicationCoordinator
import moe.ouom.neriplayer.core.download.bootstrap.ManagedLibraryRebuilder
import moe.ouom.neriplayer.core.download.catalog.preview.LegacyPreviewClipCheck
import moe.ouom.neriplayer.core.download.catalog.preview.LegacyPreviewClipCheckCodec
import moe.ouom.neriplayer.core.download.manager.recovery.markLegacyPreviewClipsFromRoot
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.METADATA_EMBEDDING_UNSUPPORTED_CONTAINER_ERROR
import moe.ouom.neriplayer.core.download.manager.runtime.recoverPostCoreDownloadOperation
import moe.ouom.neriplayer.core.download.manager.runtime.recoverPostCoreDownloadsForWorkerImpl
import moe.ouom.neriplayer.core.download.manager.commit.runDownloadedAudioMetadataPostProcessing
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioTagWriteOutcome
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioTagWriter
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.execution.METADATA_ACTION_REQUIRED_OPERATION_STATE
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.core.download.storage.ROOT_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.operation.content.promoteFileTargetWithoutReplacement
import moe.ouom.neriplayer.core.download.storage.operation.content.publicationFileIdentity
import moe.ouom.neriplayer.core.download.storage.operation.content.recordAudioPublicationTarget
import moe.ouom.neriplayer.core.download.storage.operation.content.markAudioPublicationPending
import moe.ouom.neriplayer.core.download.storage.operation.content.promotePendingAudio
import moe.ouom.neriplayer.core.download.storage.operation.content.sealAudioPublicationReceipt
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.recoverPreparedTerminalTemporaryWriteFinalizations
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.terminalTemporaryWriteCleanupJournalRoot
import moe.ouom.neriplayer.core.download.storage.operation.resolveRootBlocking
import moe.ouom.neriplayer.core.download.storage.recovery.PersistentTerminalTemporaryWriteCleanupJournal
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupTarget
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeMutationLocks
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration.Companion.milliseconds

@RunWith(AndroidJUnit4::class)
class DownloadCorePublicationInstrumentedTest {
    @Test
    fun privateNewRequestCanFinalizePreviousPendingAudio() = runBlocking {
        withStorage(false) { assertNewRequestKeepsAudioOwner(formal = false) }
    }

    @Test
    fun safNewRequestCanFinalizePreviousPendingAudio() = runBlocking {
        withStorage(true) { assertNewRequestKeepsAudioOwner(formal = false) }
    }

    @Test
    fun privateNewRequestCanFinalizePreviousFormalAudio() = runBlocking {
        withStorage(false) { assertNewRequestKeepsAudioOwner(formal = true) }
    }

    @Test
    fun safNewRequestCanFinalizePreviousFormalAudio() = runBlocking {
        withStorage(true) { assertNewRequestKeepsAudioOwner(formal = true) }
    }

    @Test
    fun privateCommitReentryPreservesAdoptedPendingPublicationOwner() = runBlocking {
        withStorage(false) { assertCommitReentryKeepsAdoptedPendingOwner() }
    }

    @Test
    fun safCommitReentryPreservesAdoptedPendingPublicationOwner() = runBlocking {
        withStorage(true) { assertCommitReentryKeepsAdoptedPendingOwner() }
    }

    private suspend fun Fixture.assertNewRequestKeepsAudioOwner(formal: Boolean) {
        val pending = commit()
        val root = ManagedDownloadStorage.resolveRootBlocking(context)
        val audio = if (formal) {
            requireNotNull(ManagedDownloadStorage.promotePendingAudio(context, root, pending)).also {
                ManagedDownloadStorage.sealAudioPublicationReceipt(context, root, it)
            }
        } else pending
        val requestId = UUID.randomUUID().toString()
        assertEquals(DownloadedAudioTagWriteOutcome.SUCCESS,
            DownloadedAudioTagWriter.write(context, audio, song, null, standardizedLyricEmbeddingEnabled = true))
        assertTrue(DownloadedAudioMetadataStore(1, 0L, "PublicationTest").persist(
            context, audio, song, downloadFinalized = true,
            metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED,
            resolveExistingSidecars = false, operationId = requestId
        ))
        val promoted = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, audio)).audio
        assertFalse(promoted.isPendingAudioWrite)
        val metadata = JSONObject(read(requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, promoted)).reference)
            .toString(Charsets.UTF_8))
        assertEquals("the execution journal must keep the current request", requestId, metadata.getString("operationId"))
        assertEquals("a new execution must retain the durable publication owner", operationId, metadata.getString("audioPublicationOwnerId"))
        assertTrue(metadata.getBoolean("downloadFinalized"))
        assertFalse(metadata.getBoolean("audioPublicationPending"))
        assertTrue(ManagedDownloadStorage.deletePendingAudioMetadata(context, fileName))
        ManagedDownloadStorage.snapshotCacheStore.invalidate()
        ManagedDownloadStorage.treeChildRegistry.clear()
        val recovered = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, promoted)).audio
        assertEquals(referenceIdentity(promoted.reference), referenceIdentity(recovered.reference))
        val nextRequestId = UUID.randomUUID().toString()
        assertTrue(DownloadedAudioMetadataStore(1, 0L, "PublicationTest").persist(
            context, recovered, song, downloadFinalized = true,
            metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED,
            resolveExistingSidecars = false, operationId = nextRequestId
        ))
        val republished = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, recovered)).audio
        val nextMetadata = JSONObject(read(requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, republished)).reference)
            .toString(Charsets.UTF_8))
        assertEquals(nextRequestId, nextMetadata.getString("operationId"))
        assertEquals("a second execution must retain the original physical owner", operationId,
            nextMetadata.getString("audioPublicationOwnerId"))
        assertFalse(nextMetadata.getBoolean("audioPublicationPending"))
        assertEquals(referenceIdentity(promoted.reference), referenceIdentity(republished.reference))
        assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
    }

    private suspend fun Fixture.assertCommitReentryKeepsAdoptedPendingOwner() {
        val pending = commit()
        prepareTaggedAudio(pending)
        val requestId = UUID.randomUUID().toString()
        val metadataStore = DownloadedAudioMetadataStore(1, 0L, "PublicationTest")
        assertTrue(metadataStore.persist(
            context, pending, song, downloadFinalized = true,
            metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED,
            resolveExistingSidecars = false, operationId = requestId
        ))
        val root = ManagedDownloadStorage.resolveRootBlocking(context)
        ManagedDownloadStorage.markAudioPublicationPending(context, root, pending)
        val taggedBytes = read(pending.reference)
        val partialTarget = createUnownedFile(taggedBytes.copyOf(257))
        ManagedDownloadStorage.recordAudioPublicationTarget(
            context, root, pending, partialTarget,
            partialTarget.takeIf { it.startsWith("/") }?.let(::publicationFileIdentity)
        )
        val originalReceipt = readPendingMetadata(fileName).getJSONObject("audioPublicationReceipt").toString()
        ManagedDownloadStorage.snapshotCacheStore.invalidate()
        ManagedDownloadStorage.treeChildRegistry.clear()

        val replayed = commit(bytes = taggedBytes, ownerOperationId = requestId)

        assertEquals("seed replay must reuse the adopted pending audio", referenceIdentity(pending.reference),
            referenceIdentity(replayed.reference))
        val replayedMetadata = JSONObject(read(requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, replayed)).reference)
            .toString(Charsets.UTF_8))
        assertEquals(requestId, replayedMetadata.getString("operationId"))
        assertEquals("seed replay must retain the original physical owner", operationId,
            replayedMetadata.optString("audioPublicationOwnerId"))
        assertEquals(originalReceipt, replayedMetadata.getJSONObject("audioPublicationReceipt").toString())
        assertTrue(replayedMetadata.getBoolean("audioPublicationPending"))
        val replayedPendingMetadata = readPendingMetadata(fileName)
        assertEquals(operationId, replayedPendingMetadata.getString("audioPublicationOwnerId"))
        assertEquals(originalReceipt, replayedPendingMetadata.getJSONObject("audioPublicationReceipt").toString())
        val cachedSnapshot = requireNotNull(ManagedDownloadStorage.snapshotCacheStore.cachedSnapshot(
            context, restorePersisted = false
        ))
        val cachedMetadata = requireNotNull(ManagedDownloadStorage.metadataForAudioEntry(cachedSnapshot, replayed))
        assertEquals(requestId, cachedMetadata.operationId)
        assertEquals("seed replay must preserve ownership in the snapshot cache", operationId,
            cachedMetadata.audioPublicationOwnerId)
        assertArrayEquals(taggedBytes, read(replayed.reference))
        assertArrayEquals(taggedBytes.copyOf(257), read(partialTarget))

        assertTrue(metadataStore.persist(
            context, replayed, song, downloadFinalized = true,
            metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED,
            resolveExistingSidecars = false, operationId = requestId
        ))
        val finalized = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, replayed)).audio
        assertFalse(finalized.isPendingAudioWrite)
        assertEquals(referenceIdentity(partialTarget), referenceIdentity(finalized.reference))
        assertArrayEquals(taggedBytes, read(finalized.reference))
        val finalizedMetadata = JSONObject(read(requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, finalized)).reference)
            .toString(Charsets.UTF_8))
        assertEquals(requestId, finalizedMetadata.getString("operationId"))
        assertEquals(operationId, finalizedMetadata.getString("audioPublicationOwnerId"))
        assertEquals(originalReceipt, finalizedMetadata.getJSONObject("audioPublicationReceipt").toString())
        assertFalse(finalizedMetadata.getBoolean("audioPublicationPending"))
        assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
    }

    @Test
    fun safStaleNegativeMetadataCacheCannotDowngradeFinalizedTags() = runBlocking {
        withStorage(true) {
            val pending = commit()
            prepareTaggedAudio(pending)
            val root = ManagedDownloadStorage.resolveRootBlocking(context) as ManagedDownloadRootHandle.TreeRoot
            val metadata = requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, pending))
            val before = JSONObject(read(metadata.reference).toString(Charsets.UTF_8))
            assertTrue(before.getBoolean("downloadFinalized"))
            hideMetadataFromTreeCache(root, metadata.name)

            ManagedDownloadStorage.markAudioPublicationPending(context, root, pending)

            val written = requireNotNull(root.tree.findFile("$fileName.npmeta.json"))
            val after = JSONObject(read(written.uri.toString()).toString(Charsets.UTF_8))
            assertTrue("a stale directory listing must not restore core-only metadata", after.getBoolean("downloadFinalized"))
            assertEquals("EMBEDDED_VERIFIED", after.getString("metadataEmbeddingState"))
            val promoted = DownloadCorePublicationCoordinator().promoteBeforePublication(context, song, pending)
            assertFalse(promoted.isPendingAudioWrite)
            val repeated = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, promoted)).audio
            assertEquals(referenceIdentity(promoted.reference), referenceIdentity(repeated.reference))
            assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
        }
    }

    @Test
    fun safStaleNegativeMetadataCacheCannotOverwriteAnotherOwner() = runBlocking {
        withStorage(true) {
            val pending = commit()
            prepareTaggedAudio(pending)
            val root = ManagedDownloadStorage.resolveRootBlocking(context) as ManagedDownloadRootHandle.TreeRoot
            val metadata = requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, pending))
            val otherOwner = JSONObject(read(metadata.reference).toString(Charsets.UTF_8))
                .put("operationId", "another-operation").put("stableKey", "5678|netease|").toString()
            requireNotNull(context.contentResolver.openOutputStream(Uri.parse(metadata.reference), "wt"))
                .use { it.write(otherOwner.toByteArray()) }
            val audioBefore = read(pending.reference)
            hideMetadataFromTreeCache(root, metadata.name)

            assertThrows(IOException::class.java) {
                ManagedDownloadStorage.markAudioPublicationPending(context, root, pending)
            }

            assertEquals(otherOwner, read(metadata.reference).toString(Charsets.UTF_8))
            assertArrayEquals(audioBefore, read(pending.reference))
        }
    }

    private fun Fixture.hideMetadataFromTreeCache(root: ManagedDownloadRootHandle.TreeRoot, metadataName: String) {
        val listing = ManagedDownloadStorage.treeChildRegistry.refreshTreeChildrenWithStatus(context, root.tree)
        assertTrue(listing.isComplete)
        assertTrue(listing.children.any { it.name == metadataName })
        ManagedDownloadStorage.treeChildRegistry.rememberTreeChildren(
            root.tree, listing.children.filterNot { it.name == metadataName }, System.currentTimeMillis(), true
        )
        assertNull(ManagedDownloadStorage.treeChildRegistry.peekTreeChildIncludingIncomplete(root.tree, metadataName))
    }

    @Test
    fun privateHashInDownloadNameCanBeTaggedAndPublished() = assertHashInDownloadName(false)

    @Test
    fun safHashInDownloadNameCanBeTaggedAndPublished() = assertHashInDownloadName(true)

    private fun assertHashInDownloadName(saf: Boolean) = runBlocking {
        withStorage(saf, fileName = "Intro - ラブリーサマーちゃん - #ラブリーミュージック - netease.mp3") {
            val pending = commit()
            assertTaggedPublication(pending)
        }
    }

    @Test
    fun privateUntaggableContainerCompletesWithSidecarMetadata() = assertUntaggableContainerCompletes(false)

    @Test
    fun safUntaggableContainerCompletesWithSidecarMetadata() = assertUntaggableContainerCompletes(true)

    @Test
    fun privateWavWithUnsupportedEmbeddedCoverPublishesVerifiedSidecars() = assertWavSidecarPublication(false)

    @Test
    fun safWavWithUnsupportedEmbeddedCoverPublishesVerifiedSidecars() = assertWavSidecarPublication(true)

    @Test
    fun privateWavWithoutCoverStillEmbedsMetadata() = runBlocking<Unit> {
        withStorage(false, fileName = "Memories of Kindness.wav") {
            val pending = commit(silentWav(), mimeType = "audio/wav")
            assertEquals(DownloadedAudioTagWriteOutcome.SUCCESS,
                DownloadedAudioTagWriter.write(context, pending, song, null, standardizedLyricEmbeddingEnabled = true))
        }
    }

    @Test
    fun privateWavWithUnreadableCoverPreservesAudioAndFails() = runBlocking<Unit> {
        withStorage(false, fileName = "Memories of Kindness.wav") {
            val original = silentWav()
            val pending = commit(original, mimeType = "audio/wav")
            val references = DownloadedSidecarReferences(
                coverReference = File(context.cacheDir, "missing-cover.png").toURI().toString(), expectedCover = true
            )
            assertEquals(DownloadedAudioTagWriteOutcome.FAILED,
                DownloadedAudioTagWriter.write(context, pending, song, references, standardizedLyricEmbeddingEnabled = true))
            assertArrayEquals(original, read(pending.reference))
        }
    }

    private fun assertWavSidecarPublication(saf: Boolean) = runBlocking<Unit> {
        withStorage(saf, fileName = "Memories of Kindness.wav") {
            val original = silentWav()
            val pending = commit(original, mimeType = "audio/wav")
            val coverBytes = ByteArrayOutputStream().use { output ->
                val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(android.graphics.Color.BLUE)
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    output.toByteArray()
                } finally {
                    bitmap.recycle()
                }
            }
            val cover = requireNotNull(ManagedDownloadStorage.commitCoverBytes(context, coverBytes, "wav-cover.png", "image/png"))
            val lyrics = listOf("[00:00.00]original", "[00:00.00]translated", "[00:00.00]romanized")
            val references = lyrics.mapIndexed { index, text ->
                requireNotNull(ManagedDownloadStorage.overwriteLyric(context, "wav-$index.lrc", text))
            }
            val sidecars = DownloadedSidecarReferences(
                coverReference = cover.reference, lyricReference = references[0],
                translatedLyricReference = references[1], romanizedLyricReference = references[2],
                expectedCover = true, expectedLyric = true, expectedTranslatedLyric = true, expectedRomanizedLyric = true,
                lyricContent = lyrics[0], translatedLyricContent = lyrics[1], romanizedLyricContent = lyrics[2]
            )
            assertEquals(GlobalDownloadManager.MetadataPostProcessingResult.UNSUPPORTED_CONTAINER,
                GlobalDownloadManager.runDownloadedAudioMetadataPostProcessing(context, pending, song, sidecars))
            assertArrayEquals(original, read(pending.reference))
            assertTrue(DownloadedAudioMetadataStore(1, 0L, "PublicationTest").persist(
                context, pending, song, sidecars, downloadFinalized = true,
                metadataEmbeddingState = DownloadedAudioEmbeddingState.UNSUPPORTED_CONTAINER,
                resolveExistingSidecars = false, operationId = operationId
            ))
            val published = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, pending)).audio
            assertFalse(published.isPendingAudioWrite)
            assertArrayEquals(original, read(published.reference))
            val metadata = requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, published))
                .let { JSONObject(read(it.reference).toString(Charsets.UTF_8)) }
            assertTrue(metadata.getBoolean("downloadFinalized"))
            assertEquals("UNSUPPORTED_CONTAINER", metadata.getString("metadataEmbeddingState"))
            assertArrayEquals(coverBytes, read(metadata.getString("coverPath")))
            listOf("lyricPath", "translatedLyricPath", "romanizedLyricPath").forEachIndexed { index, key ->
                assertEquals(lyrics[index], read(metadata.getString(key)).toString(Charsets.UTF_8))
            }
        }
    }

    private fun silentWav(): ByteArray {
        val sampleRate = 8_000
        val pcm = ByteArray(sampleRate * 2 * 13 / 10)
        return ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcm.size)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size)
            put(pcm)
        }.array()
    }

    private fun assertUntaggableContainerCompletes(saf: Boolean) = runBlocking {
        withStorage(saf, fileName = "Memories of Kindness.webm") {
            val pending = commit()
            val original = read(pending.reference)
            withPostCoreOperation("CORE_COMMITTED") { request ->
                GlobalDownloadManager.recoverPostCoreDownloadOperation(
                    context, song, operationId, request.attemptId,
                    requireNotNull(GlobalDownloadManager.downloadAdmissionGate.openTicketOrNull())
                )
                assertUntaggableCompletion(original)
            }
        }
    }

    @Test
    fun legacyUntaggableActionRequiredOperationCompletesOnPostCoreRecovery() = runBlocking {
        withStorage(false, fileName = "Memories of Kindness.webm") {
            val pending = commit()
            val original = read(pending.reference)
            assertTrue(DownloadedAudioMetadataStore(1, 0L, "PublicationTest").persist(
                context, pending, song, downloadFinalized = false,
                metadataEmbeddingState = DownloadedAudioEmbeddingState.UNSUPPORTED_CONTAINER,
                resolveExistingSidecars = false, operationId = operationId
            ))
            withPostCoreOperation("DEGRADED_COMPLETE") {
                assertTrue(DownloadExecutionRoomStore.updateState(
                    context, operationId, METADATA_ACTION_REQUIRED_OPERATION_STATE,
                    METADATA_EMBEDDING_UNSUPPORTED_CONTAINER_ERROR
                ))
                GlobalDownloadManager.recoverPostCoreDownloadsForWorkerImpl(context)
                assertUntaggableCompletion(original)
            }
        }
    }

    private suspend fun Fixture.assertUntaggableCompletion(original: ByteArray) {
        assertTrue(GlobalDownloadManager.assetEnrichmentCoordinator.awaitCompletion(setOf(operationId), 10_000L))
        val audio = ManagedDownloadStorage.findDownloadedAudio(context, song, forceRefresh = true)
        val metadata = audio?.let { ManagedDownloadStorage.findMetadataForAudio(context, it) }
            ?.let { JSONObject(read(it.reference).toString(Charsets.UTF_8)) }
        assertEquals(
            listOf("published=true", "finalized=true", "embedding=UNSUPPORTED_CONTAINER"),
            listOf(
                "published=${audio?.isPendingAudioWrite == false && finalNames().contains(fileName)}",
                "finalized=${metadata?.optBoolean("downloadFinalized")}",
                "embedding=${metadata?.optString("metadataEmbeddingState")}"
            )
        )
        assertTrue(
            "operation must leave the action-required path",
            DownloadExecutionRoomStore.state(context, operationId) in setOf("FINALIZED", "COMPLETED")
        )
        assertArrayEquals(original, read(requireNotNull(audio).reference))
    }

    private suspend fun Fixture.withPostCoreOperation(
        state: String,
        block: suspend (DownloadExecutionRequest) -> Unit
    ) {
        val request = DownloadExecutionRequest(operationId = operationId, song = song, requiresWifiNetwork = false)
        DownloadExecutionRoomStore.upsert(context, request, state)
        try {
            block(request)
        } finally {
            GlobalDownloadManager.taskStore.removeDownloadTask(song.stableKey())
            DownloadExecutionRoomStore.delete(context, operationId)
            val dao = NeriUserDataDatabase.getInstance(context).managedDownloadArtifactDao()
            dao.findAllByStableKey(song.stableKey()).forEach { artifact ->
                dao.deleteIfUnchanged(artifact.rootKey, artifact.stableKey, artifact.state,
                    artifact.leaseId, artifact.updatedAtMs)
            }
        }
    }

    @Test
    fun privateLegacyNeteasePreviewClipIsMarkedWithoutTouchingFiles() = runBlocking {
        withStorage(false) { assertLegacyPreviewClipMark(catalogDurationMs = 233_000L, expectedMarked = true) }
    }

    @Test
    fun safLegacyNeteasePreviewClipIsMarkedWithoutTouchingFiles() = runBlocking {
        withStorage(true) { assertLegacyPreviewClipMark(catalogDurationMs = 233_000L, expectedMarked = true) }
    }

    @Test
    fun privateLegacyNeteaseCompleteSongIsNotMarked() = runBlocking {
        withStorage(false) { assertLegacyPreviewClipMark(catalogDurationMs = song.durationMs, expectedMarked = false) }
    }

    private suspend fun Fixture.assertLegacyPreviewClipMark(catalogDurationMs: Long, expectedMarked: Boolean) {
        val root = ManagedDownloadStorage.resolveRootBlocking(context)
        val audio = requireNotNull(ManagedDownloadStorage.promotePendingAudio(context, root, commit())).also {
            ManagedDownloadStorage.sealAudioPublicationReceipt(context, root, it)
        }
        ManagedDownloadStorage.deletePendingAudioMetadata(context, fileName)
        val legacyMetadata = JSONObject()
            .put("stableKey", song.stableKey())
            .put("songId", song.id)
            .put("name", song.name)
            .put("artist", song.artist)
            .put("album", song.album)
            .put("identityAlbum", "netease")
            .put("audioFileName", audio.name)
            .put("durationMs", catalogDurationMs)
            .put("downloadFinalized", true)
            .put("metadataEmbeddingState", "LEGACY_V15_FINALIZED")
            .put("createdAtSource", "LEGACY_V15")
        assertTrue(ManagedDownloadStorage.saveMetadata(context, audio, legacyMetadata.toString()))
        ManagedDownloadStorage.snapshotCacheStore.invalidate()
        val metadataReference = requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, audio)).reference
        val audioBefore = read(audio.reference)
        val metadataBefore = read(metadataReference)
        val dao = NeriUserDataDatabase.getInstance(context).syncMetadataDao()
        val previousChecks = dao.getMigrationMetadata(LegacyPreviewClipCheckCodec.METADATA_KEY)
        try {
            val check = awaitLegacyPreviewClipCheck(audio.reference)
            assertTrue(
                "duration must come from the audio file: $check",
                (check.audioDurationMs ?: 0L) in 1L..5_000L
            )
            assertEquals(
                if (expectedMarked) audio.sizeBytes else null,
                GlobalDownloadManager.legacyPreviewClips.value[audio.reference]
            )
            assertArrayEquals(audioBefore, read(audio.reference))
            assertArrayEquals(metadataBefore, read(metadataReference))
        } finally {
            if (previousChecks == null) {
                dao.deleteMigrationMetadata(listOf(LegacyPreviewClipCheckCodec.METADATA_KEY))
            } else {
                dao.upsertMigrationMetadata(previousChecks)
            }
        }
    }

    private suspend fun Fixture.awaitLegacyPreviewClipCheck(reference: String): LegacyPreviewClipCheck {
        val dao = NeriUserDataDatabase.getInstance(context).syncMetadataDao()
        return withTimeout(30_000L) {
            var check: LegacyPreviewClipCheck? = null
            while (check == null) {
                while (GlobalDownloadManager.startupRecoveryState.legacyPreviewClipCheck.isActive) delay(20L)
                GlobalDownloadManager.markLegacyPreviewClipsFromRoot(context)
                while (GlobalDownloadManager.startupRecoveryState.legacyPreviewClipCheck.isActive) delay(20L)
                check = LegacyPreviewClipCheckCodec.decode(
                    dao.getMigrationMetadata(LegacyPreviewClipCheckCodec.METADATA_KEY)?.value
                )[reference]
            }
            check
        }
    }

    @Test
    fun privateCachedPendingAudioReturnsReferenceForFinalization() = runBlocking {
        withStorage(false) { assertCachedDownloadReturnsAudio(finalized = false) }
    }

    @Test
    fun safCachedPendingAudioReturnsReferenceForFinalization() = runBlocking {
        withStorage(true) { assertCachedDownloadReturnsAudio(finalized = false) }
    }

    @Test
    fun privateCachedFinalAudioReturnsReferenceWithoutAnotherTransfer() = runBlocking {
        withStorage(false) { assertCachedDownloadReturnsAudio(finalized = true) }
    }

    @Test
    fun safCachedFinalAudioReturnsReferenceWithoutAnotherTransfer() = runBlocking {
        withStorage(true) { assertCachedDownloadReturnsAudio(finalized = true) }
    }

    private suspend fun Fixture.assertCachedDownloadReturnsAudio(finalized: Boolean) {
        val pending = commit()
        val expected = if (finalized) {
            prepareTaggedAudio(pending)
            DownloadCorePublicationCoordinator().promoteBeforePublication(context, song, pending)
        } else {
            pending
        }
        ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        val original = read(expected.reference)
        val attemptId = GlobalDownloadManager.taskStore.ensureDownloadTasks(listOf(song))
            .getValue(song.stableKey())
        try {
            repeat(2) {
                val resumed = AudioDownloadManager.songExecution.downloadSongOnIo(
                    context = context,
                    song = song,
                    attemptId = attemptId,
                    operationId = UUID.randomUUID().toString()
                )
                assertNotNull("a cache hit must return the audio that finalization will consume", resumed)
                assertEquals(referenceIdentity(expected.reference), referenceIdentity(requireNotNull(resumed).reference))
                assertArrayEquals(original, read(resumed.reference))
            }
        } finally {
            GlobalDownloadManager.taskStore.removeDownloadTask(song.stableKey(), attemptId)
        }
        if (!finalized) {
            prepareTaggedAudio(expected)
            val published = DownloadCorePublicationCoordinator()
                .promoteBeforePublication(context, song, expected)
            assertFalse(published.isPendingAudioWrite)
            assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
        }
    }

    @Test
    fun privateInterruptedPublicationStaysHiddenAcrossProcessDeath() = runBlocking {
        assertInterruptedPublicationProcessDeath(false)
    }

    @Test
    fun safInterruptedPublicationStaysHiddenAcrossProcessDeath() = runBlocking {
        assertInterruptedPublicationProcessDeath(true)
    }

    @Test
    fun safProviderRenameCollisionRefreshesTheStaleRootBeforeRetrying() = runBlocking {
        assertSafProviderCollisionRecovery(autoRenameCollision = true)
    }

    @Test
    fun safProviderNullCollisionRefreshesTheStaleRootBeforeRetrying() = runBlocking {
        assertSafProviderCollisionRecovery(autoRenameCollision = false)
    }

    @Test
    fun privatePendingMetadataCleanupWaitsForAudioPublication() = runBlocking {
        assertPendingMetadataCleanupWaitsForAudioPublication(saf = false)
    }

    @Test
    fun safPendingMetadataCleanupWaitsForAudioPublication() = runBlocking {
        assertPendingMetadataCleanupWaitsForAudioPublication(saf = true)
    }

    private suspend fun assertPendingMetadataCleanupWaitsForAudioPublication(saf: Boolean) {
        withStorage(saf) {
            val pending = commit()

            assertFalse(
                "core commit cleanup must retain the pending publication identity",
                ManagedDownloadStorage.deletePendingAudioMetadata(context, fileName)
            )
            assertEquals(operationId, readPendingMetadata(fileName).getString("operationId"))

            prepareTaggedAudio(pending)
            val published = requireNotNull(
                ManagedDownloadStorage.promoteFinalizedPendingAudio(context, pending)
            ).audio

            assertFalse(published.isPendingAudioWrite)
            assertTrue(ManagedDownloadStorage.deletePendingAudioMetadata(context, fileName))
            assertFalse(hasPendingMetadata(fileName))
        }
    }

    private suspend fun assertSafProviderCollisionRecovery(autoRenameCollision: Boolean) {
        withStorage(true) {
            val pending = commit()
            prepareTaggedAudio(pending)
            val taggedBytes = read(pending.reference)
            val root = ManagedDownloadStorage.resolveRootBlocking(context) as ManagedDownloadRootHandle.TreeRoot
            val partialTarget = createUnownedFile(taggedBytes.copyOf(257))
            ManagedDownloadStorage.recordAudioPublicationTarget(
                context = context,
                root = root,
                pending = pending,
                targetReference = partialTarget
            )
            if (autoRenameCollision) {
                context.contentResolver.call(
                    root.tree.uri,
                    ManagedDownloadMigrationTestDocumentProvider.AUTO_RENAME_NEXT_COLLISION,
                    null,
                    null
                )
            }

            // createUnownedFile 绕过应用缓存，模拟文件管理器在完整快照后写入同名目标
            val promoted = DownloadCorePublicationCoordinator()
                .promoteBeforePublication(context, song, pending)

            assertFalse(promoted.isPendingAudioWrite)
            assertEquals(referenceIdentity(partialTarget), referenceIdentity(promoted.reference))
            assertArrayEquals(taggedBytes, read(promoted.reference))
            assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
        }
    }

    private suspend fun assertInterruptedPublicationProcessDeath(saf: Boolean) {
        val phase = InstrumentationRegistry.getArguments().getString("publicationPhase")
        require(phase == null || phase == "seed" || phase == "recover")
        withStorage(saf, phase = phase) {
            val marker = File(context.filesDir, "publication-phase.json")
            if (phase != "recover") {
                val pending = commit()
                prepareTaggedAudio(pending)
                val root = ManagedDownloadStorage.resolveRootBlocking(context)
                ManagedDownloadStorage.markAudioPublicationPending(context, root, pending)
                val partial = createUnownedFile(read(pending.reference).copyOf(257))
                ManagedDownloadStorage.recordAudioPublicationTarget(context, root, pending, partial,
                    partial.takeIf { it.startsWith("/") }?.let(::publicationFileIdentity))
                marker.writeText(JSONObject().put("pid", Process.myPid()).put("operationId", operationId)
                    .put("reference", pending.reference).put("partialReference", partial).toString())
            }
            if (phase == "seed") awaitProcessDeathAtSeedCheckpoint()
            if (phase != "seed") {
                val state = JSONObject(marker.readText())
                if (phase == "recover") assertFalse("recovery must use a fresh process", state.getInt("pid") == Process.myPid())
                ManagedDownloadStorage.snapshotCacheStore.invalidate()
                ManagedDownloadStorage.treeChildRegistry.clear()
                val before = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
                assertTrue("a persisted partial target must stay hidden", ManagedLibraryRebuilder.plan(before).isEmpty())
                val pending = requireNotNull(ManagedDownloadStorage.queryStoredEntry(context, state.getString("reference")))
                val bytes = read(pending.reference)
                val promoted = DownloadCorePublicationCoordinator().promoteBeforePublication(context, song, pending)
                assertFalse(promoted.isPendingAudioWrite)
                assertEquals(referenceIdentity(state.getString("partialReference")), referenceIdentity(promoted.reference))
                assertArrayEquals(bytes, read(promoted.reference))
                val after = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
                assertEquals(listOf(song.stableKey()), ManagedLibraryRebuilder.plan(after).map { it.stableKey })
                assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
            }
        }
    }

    @Test
    fun privateReceiptCreationFailureRemovesOnlyTheNewEmptyTarget() = runBlocking {
        withStorage(false) {
            val pending = File(context.cacheDir, "receipt-failure-pending.mp3").apply { writeBytes(payload) }
            val target = File(context.cacheDir, "receipt-failure-final.mp3")
            assertThrows(IOException::class.java) {
                ManagedDownloadStorage.promoteFileTargetWithoutReplacement(pending, target, target.name,
                    onTargetCreated = { throw IOException("injected receipt failure") })
            }
            assertFalse("a failed receipt cannot leave an unclaimable target", target.exists())
            assertArrayEquals(payload, pending.readBytes())
            ManagedDownloadStorage.promoteFileTargetWithoutReplacement(pending, target, target.name,
                onTargetCreated = {})
            assertArrayEquals(payload, target.readBytes())
            assertFalse(pending.exists())
        }
    }

    @Test
    fun privateReceiptCreationFailurePreservesAReplacedTarget() = runBlocking {
        withStorage(false) {
            val pending = File(context.cacheDir, "receipt-replaced-pending.mp3").apply { writeBytes(payload) }
            val target = File(context.cacheDir, "receipt-replaced-final.mp3")
            val owned = File(context.cacheDir, "receipt-replaced-owned.mp3")
            val foreign = byteArrayOf(7, 1, 9)
            assertThrows(IOException::class.java) {
                ManagedDownloadStorage.promoteFileTargetWithoutReplacement(pending, target, target.name,
                    onTargetCreated = {
                        check(target.renameTo(owned))
                        target.writeBytes(foreign)
                        throw IOException("injected receipt failure after replacement")
                    })
            }
            assertArrayEquals(foreign, target.readBytes())
            assertArrayEquals(payload, pending.readBytes())
        }
    }

    @Test
    fun safFinalizationDoesNotReadUnrelatedMetadataAsTheLibraryGrows() = runBlocking {
        val performanceEvidence = File(
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "pr396-finalization-performance.log"
        )
        performanceEvidence.delete()
        GlobalDownloadManager.startupRecoveryState.startupRecoveryMutex.withLock {
            GlobalDownloadManager.startupRecoveryState.pendingDownloadRecoverySlot.withLock {
                awaitConcurrentCatalogReadersIdle()
                for (size in listOf(0, 64, 512, 850, 4096, 8192)) withStorage(
                    saf = true,
                    startupRecoveryLockHeld = true
                ) {
                    val root = ManagedDownloadStorage.resolveRootBlocking(context) as ManagedDownloadRootHandle.TreeRoot
                    repeat(size) { index ->
                        val name = "background-$index.mp3"
                        val audio = requireNotNull(root.tree.createFile("audio/mpeg", name))
                        requireNotNull(context.contentResolver.openOutputStream(audio.uri)).use { it.write(payload) }
                        val metadata = requireNotNull(root.tree.createFile("application/json", "$name.npmeta.json"))
                        val json = JSONObject().put("stableKey", "background-$index|netease|")
                            .put("songId", 100_000 + index).put("name", "background-$index")
                            .put("audioFileName", name).put("downloadFinalized", true)
                            .put("metadataEmbeddingState", "EMBEDDED_VERIFIED").toString()
                        requireNotNull(context.contentResolver.openOutputStream(metadata.uri)).use { it.write(json.toByteArray()) }
                    }
                    ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
                    awaitConcurrentCatalogReadersIdle()
                    withTerminalTemporaryWriteCleanupPaused {
                        fun counters() = requireNotNull(context.contentResolver.call(
                            root.tree.uri, ManagedDownloadMigrationTestDocumentProvider.QUERY_COUNT, null, null
                        ))
                        val before = counters()
                        val started = System.nanoTime()
                        var previousTime = started
                        var previousQueries = before.getInt("count")
                        var previousMetadataReads = before.getInt("metadataReads")
                        fun measureStage(stage: String): Int {
                            val now = System.nanoTime()
                            val current = counters()
                            val queries = current.getInt("count")
                            val queryDelta = queries - previousQueries
                            val metadataReadDelta = current.getInt("metadataReads") - previousMetadataReads
                            val line = "library=$size stage=$stage elapsedMs=${(now - previousTime) / 1_000_000} " +
                                "childQueries=$queryDelta metadataReads=$metadataReadDelta"
                            android.util.Log.i("NeriFinalizationPerformance", line)
                            performanceEvidence.appendText("$line\n")
                            previousTime = now
                            previousQueries = queries
                            previousMetadataReads = current.getInt("metadataReads")
                            return queryDelta
                        }
                        val pending = commit()
                        assertEquals("core commit must reuse the complete root snapshot", 0, measureStage("core"))
                        prepareTaggedAudio(pending, checkFinalName = false)
                        assertEquals("metadata replacement must use its cached SAF reference", 0, measureStage("metadata"))
                        val published = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, pending)).audio
                        assertEquals("publication must validate its returned document directly", 0, measureStage("publish"))
                        assertTrue(ManagedDownloadStorage.deletePendingAudioMetadata(context, fileName))
                        assertNull(ManagedDownloadStorage.queryStoredEntry(context, pending.reference))
                        assertFalse(requireNotNull(ManagedDownloadStorage.queryStoredEntry(context, published.reference)).isPendingAudioWrite)
                        assertEquals("receipt cleanup must update the cached snapshot", 0, measureStage("cleanup"))
                        val after = counters()
                        val metadataReads = after.getInt("metadataReads") - before.getInt("metadataReads")
                        val summary = "library=$size elapsedMs=${(System.nanoTime() - started) / 1_000_000} " +
                            "metadataReads=$metadataReads childQueries=${after.getInt("count") - before.getInt("count")}"
                        android.util.Log.i("NeriFinalizationPerformance", summary)
                        performanceEvidence.appendText("$summary\n")
                        assertTrue("finalizing one song must not read $size unrelated metadata files: $metadataReads", metadataReads <= 48)
                    }
                }
            }
        }
    }

    /** 后台终态清理会在退避重试时枚举目录，测量窗口内暂停它，避免把清理的查询算进发布路径 */
    private suspend fun <T> withTerminalTemporaryWriteCleanupPaused(block: suspend () -> T): T {
        val cleanupMutex = GlobalDownloadManager.terminalTemporaryWriteCleanup.mutex
        withTimeout(60_000.milliseconds) {
            while (true) {
                GlobalDownloadManager.terminalTemporaryWriteCleanup.currentJob?.join()
                cleanupMutex.lock()
                if (GlobalDownloadManager.terminalTemporaryWriteCleanup.currentJob?.isActive != true) break
                cleanupMutex.unlock()
            }
        }
        try {
            return block()
        } finally {
            cleanupMutex.unlock()
        }
    }

    private suspend fun awaitConcurrentCatalogReadersIdle() {
        withTimeout(15_000.milliseconds) {
            while (
                GlobalDownloadManager.startupRecoveryState.finalizedCoverRepair.isActive ||
                    GlobalDownloadManager.catalogPersistence.reconcileJob?.isActive == true ||
                    GlobalDownloadManager.catalogRefresh.refreshJob?.isActive == true
            ) {
                delay(25.milliseconds)
            }
        }
    }

    @Test
    fun safPreparedFinalizationRecoveryScansEachRootOnlyOnce() = runBlocking {
        GlobalDownloadManager.startupRecoveryState.startupRecoveryMutex.withLock {
            GlobalDownloadManager.startupRecoveryState.pendingDownloadRecoverySlot.withLock {
                awaitConcurrentCatalogReadersIdle()
                withStorage(saf = true, startupRecoveryLockHeld = true) {
                    withTerminalTemporaryWriteCleanupPaused {
                        val root = ManagedDownloadStorage.resolveRootBlocking(context)
                        val journalRoot = ManagedDownloadStorage.terminalTemporaryWriteCleanupJournalRoot(root)
                        val preferences = context.getSharedPreferences(
                            "terminal_temporary_write_cleanup_v1",
                            Context.MODE_PRIVATE
                        )
                        assertTrue(preferences.edit().clear().commit())
                        try {
                            repeat(64) { index ->
                                assertTrue(
                                    PersistentTerminalTemporaryWriteCleanupJournal.prepareFinalizationTargets(
                                        context = context,
                                        root = journalRoot,
                                        pendingAudioName = "pending-$index.mp3",
                                        finalAudioName = "final-$index.mp3",
                                        expectedOperationId = "operation-$index",
                                        targets = listOf(
                                            TerminalTemporaryWriteCleanupTarget("final-$index.mp3.npmeta.json")
                                        )
                                    ) != null
                                )
                            }
                            val provider = (root as ManagedDownloadRootHandle.TreeRoot).tree.uri
                            awaitConcurrentCatalogReadersIdle()
                            ManagedDownloadStorage.treeChildRegistry.clear()
                            fun queryCount() = requireNotNull(
                                context.contentResolver.call(
                                    provider,
                                    ManagedDownloadMigrationTestDocumentProvider.QUERY_COUNT,
                                    null,
                                    null
                                )
                            ).getInt("count")
                            val before = queryCount()
                            ManagedDownloadStorage.recoverPreparedTerminalTemporaryWriteFinalizations(context)
                            assertEquals(
                                "recovery cost must depend on roots instead of preparation count",
                                1,
                                queryCount() - before
                            )
                        } finally {
                            assertTrue(preferences.edit().clear().commit())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun safPublicationCopyDoesNotHoldTheDirectoryMutationLock() = runBlocking {
        withStorage(true) {
            val pending = commit()
            prepareTaggedAudio(pending)
            val root = ManagedDownloadStorage.resolveRootBlocking(context) as ManagedDownloadRootHandle.TreeRoot
            val provider = root.tree.uri
            val gate = ManagedDownloadMigrationTestDocumentProvider.PUBLICATION_WRITE_GATE
            context.contentResolver.call(provider, gate, "arm", Bundle().apply { putString("name", fileName) })
            val executor = Executors.newFixedThreadPool(2)
            val publication = executor.submit<ManagedDownloadStorage.StoredEntry?> {
                runBlocking { ManagedDownloadStorage.promotePendingAudio(context, root, pending) }
            }
            try {
                assertTrue(requireNotNull(context.contentResolver.call(provider, gate, "await", null)).getBoolean("entered"))
                val unrelatedWrite = executor.submit<Boolean> {
                    ManagedDownloadTreeMutationLocks.withLock(root.tree.uri) { true }
                }
                assertTrue(unrelatedWrite.get(2, TimeUnit.SECONDS))
                val duringCopy = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
                assertTrue("a scan must not publish the partially copied formal audio", ManagedLibraryRebuilder.plan(duringCopy).isEmpty())
            } finally {
                context.contentResolver.call(provider, gate, "release", null)
                val published = requireNotNull(publication.get(10, TimeUnit.SECONDS))
                assertFalse(published.isPendingAudioWrite)
                executor.shutdown()
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
                ManagedDownloadStorage.sealAudioPublicationReceipt(context, root, published)
            }
            val complete = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
            assertEquals(listOf(song.stableKey()), ManagedLibraryRebuilder.plan(complete).map { it.stableKey })
        }
    }

    @Test
    fun privateSealedPublicationStaysVisibleWithAnUnremovedTemporaryReceipt() = runBlocking {
        withStorage(false) { assertSealedPublicationStaysVisibleWithTemporaryReceipt() }
    }

    @Test
    fun safSealedPublicationStaysVisibleWithAnUnremovedTemporaryReceipt() = runBlocking {
        withStorage(true) { assertSealedPublicationStaysVisibleWithTemporaryReceipt() }
    }

    @Test
    fun safSealedPublicationStaysVisibleWhenMetadataSaveMissesTheCache() = runBlocking {
        withStorage(true) { assertSealedPublicationStaysVisibleWithTemporaryReceipt(staleMetadataCache = true) }
    }

    private suspend fun Fixture.assertSealedPublicationStaysVisibleWithTemporaryReceipt(staleMetadataCache: Boolean = false) {
        val pending = commit()
        prepareTaggedAudio(pending)
        val root = ManagedDownloadStorage.resolveRootBlocking(context)
        val promoted = requireNotNull(ManagedDownloadStorage.promotePendingAudio(context, root, pending))
        val receiptReference = pendingMetadataReference(fileName)
        val receipt = read(receiptReference)
        assertTrue(JSONObject(receipt.toString(Charsets.UTF_8)).optBoolean("audioPublicationPending"))
        ManagedDownloadStorage.sealAudioPublicationReceipt(context, root, promoted)
        if (receiptReference.startsWith("/")) {
            File(receiptReference).writeBytes(receipt)
        } else {
            requireNotNull(context.contentResolver.openOutputStream(Uri.parse(receiptReference), "wt")).use { it.write(receipt) }
        }
        val entry = requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, promoted))
        val metadata = JSONObject(requireNotNull(ManagedDownloadStorage.readText(context, entry.reference)))
        assertFalse(metadata.getBoolean("audioPublicationPending"))
        metadata.remove("audioPublicationPending")
        if (staleMetadataCache) {
            hideMetadataFromTreeCache(root as ManagedDownloadRootHandle.TreeRoot, entry.name)
        }
        assertTrue(ManagedDownloadStorage.saveMetadata(context, promoted, metadata.toString()))
        ManagedDownloadStorage.snapshotCacheStore.invalidate()
        ManagedDownloadStorage.treeChildRegistry.clear()
        val complete = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        assertEquals(listOf(song.stableKey()), ManagedLibraryRebuilder.plan(complete).map { it.stableKey })
        val refreshed = requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, promoted))
        assertFalse(JSONObject(requireNotNull(ManagedDownloadStorage.readText(context, refreshed.reference))).optBoolean("audioPublicationPending"))
    }

    @Test
    fun privateCachedSnapshotDoesNotWaitForUnrelatedFullScan() = runBlocking {
        withStorage(false) { assertCachedSnapshotDoesNotWaitForFullScan() }
    }

    @Test
    fun safCachedSnapshotDoesNotWaitForUnrelatedFullScan() = runBlocking {
        withStorage(true) { assertCachedSnapshotDoesNotWaitForFullScan() }
    }

    private suspend fun Fixture.assertCachedSnapshotDoesNotWaitForFullScan() {
        val audio = commit()
        val before = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context)
        assertTrue(before.pendingAudioEntries.any { it.reference == audio.reference })
        val executor = Executors.newFixedThreadPool(2)
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = executor.submit {
            synchronized(ManagedDownloadStorage.snapshotBuildLock) {
                locked.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
        }
        try {
            assertTrue(locked.await(5, TimeUnit.SECONDS))
            val lookup = executor.submit<ManagedDownloadStorage.DownloadLibrarySnapshot> {
                runBlocking { ManagedDownloadStorage.buildDownloadLibrarySnapshot(context) }
            }
            assertTrue(before === lookup.get(2, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            holder.get(5, TimeUnit.SECONDS)
            executor.shutdown()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun privateCoreRemainsPendingUntilMetadataIsFinalized() = runBlocking {
        withStorage(false) { assertCoreRemainsPending() }
    }

    @Test
    fun safCoreRemainsPendingUntilMetadataIsFinalized() = runBlocking {
        withStorage(true) { assertCoreRemainsPending() }
    }

    @Test
    fun privateCommitReentryReusesTheSameOperationPendingBytes() = runBlocking {
        withStorage(false) { assertCommitReentryReusesPending() }
    }

    @Test
    fun safCommitReentryReusesTheSameOperationPendingBytes() = runBlocking {
        withStorage(true) { assertCommitReentryReusesPending() }
    }

    @Test
    fun privateColdCacheReentryReusesTheSameOperationPendingBytes() = runBlocking {
        withStorage(false) { assertCommitReentryReusesPending(coldCache = true) }
    }

    @Test
    fun safColdCacheReentryReusesTheSameOperationPendingBytes() = runBlocking {
        withStorage(true) { assertCommitReentryReusesPending(coldCache = true) }
    }

    @Test
    fun privateDifferentOwnerKeepsItsOwnPendingIdentity() = runBlocking {
        withStorage(false) { assertDifferentOwnerIsPreserved() }
    }

    @Test
    fun safDifferentOwnerKeepsItsOwnPendingIdentity() = runBlocking {
        withStorage(true) { assertDifferentOwnerIsPreserved() }
    }

    @Test
    fun privateCommitPreservesAnUnownedSameNameFile() = runBlocking {
        withStorage(false) { assertUnownedFileIsPreserved() }
    }

    @Test
    fun safCommitPreservesAnUnownedSameNameFile() = runBlocking {
        withStorage(true) { assertUnownedFileIsPreserved() }
    }

    @Test
    fun privateCommitDoesNotReuseDifferentBytesFromTheSameOperation() = runBlocking {
        withStorage(false) { assertDifferentBytesArePreserved() }
    }

    @Test
    fun safCommitDoesNotReuseDifferentBytesFromTheSameOperation() = runBlocking {
        withStorage(true) { assertDifferentBytesArePreserved() }
    }

    @Test
    fun privatePendingTagsAreReadBackBeforeFinalPublication() = runBlocking {
        withStorage(false) { assertTaggedPublication() }
    }

    @Test
    fun safPendingTagsAreReadBackBeforeFinalPublication() = runBlocking {
        withStorage(true) { assertTaggedPublication() }
    }

    @Test
    fun privateExistingFormalCoreReusesItsOperationAndFinishesTags() = runBlocking {
        withStorage(false) { assertExistingFormalCoreReentry() }
    }

    @Test
    fun safExistingFormalCoreReusesItsOperationAndFinishesTags() = runBlocking {
        withStorage(true) { assertExistingFormalCoreReentry() }
    }

    @Test
    fun privateProcessDeathReusesPendingBytesBeforePublication() = runBlocking {
        assertProcessDeathPublication(false)
    }

    @Test
    fun safProcessDeathReusesPendingBytesBeforePublication() = runBlocking {
        assertProcessDeathPublication(true)
    }

    @Test
    fun privateLateUnknownTargetIsPreservedWithoutClaimingIt() = runBlocking {
        withStorage(false) { assertLateUnknownTargetIsPreserved() }
    }

    @Test
    fun safLateUnknownTargetIsPreservedWithoutClaimingIt() = runBlocking {
        withStorage(true) { assertLateUnknownTargetIsPreserved() }
    }

    @Test
    fun privateLateDifferentBytesTargetPreservesBothFiles() = runBlocking {
        withStorage(false) { assertLateUnknownTargetIsPreserved(differentBytes = true) }
    }

    @Test
    fun safLateDifferentBytesTargetPreservesBothFiles() = runBlocking {
        withStorage(true) { assertLateUnknownTargetIsPreserved(differentBytes = true) }
    }

    @Test
    fun privateMissingPendingCannotClaimUnknownFormalTarget() = runBlocking {
        withStorage(false) { assertLateUnknownTargetIsPreserved(pendingMissing = true) }
    }

    @Test
    fun safMissingPendingCannotClaimUnknownFormalTarget() = runBlocking {
        withStorage(true) { assertLateUnknownTargetIsPreserved(pendingMissing = true) }
    }

    @Test
    fun privateInterruptedOwnedPublicationResumesItsTarget() = runBlocking {
        withStorage(false) { assertInterruptedOwnedPublication() }
    }

    @Test
    fun safInterruptedOwnedPublicationResumesItsTarget() = runBlocking {
        withStorage(true) { assertInterruptedOwnedPublication() }
    }

    @Test
    fun privatePublicationReceiptSurvivesPendingCleanupAndMetadataSave() = runBlocking {
        withStorage(false) { assertPublicationReceiptSurvivesCleanup() }
    }

    @Test
    fun safPublicationReceiptSurvivesPendingCleanupAndMetadataSave() = runBlocking {
        withStorage(true) { assertPublicationReceiptSurvivesCleanup() }
    }

    @Test
    fun safPublicationReceiptSurvivesMetadataSaveWithStaleNegativeCache() = runBlocking {
        withStorage(true) { assertPublicationReceiptSurvivesCleanup(staleMetadataCache = true) }
    }

    @Test
    fun safStalePendingSizeUsesOnlyTheVerifiedPublicationTarget() = runBlocking {
        withStorage(true) {
            val pending = commit()
            prepareTaggedAudio(pending)
            val promoted = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, pending)).audio
            assertTrue("TagLib must have changed the old pending size", promoted.sizeBytes > pending.sizeBytes)
            val taggedBytes = read(promoted.reference)
            assertTrue(ManagedDownloadStorage.deletePendingAudioMetadata(context, fileName))
            ManagedDownloadStorage.snapshotCacheStore.invalidate()
            ManagedDownloadStorage.treeChildRegistry.clear()
            val recovered = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, pending)).audio
            assertEquals(referenceIdentity(promoted.reference), referenceIdentity(recovered.reference))
            assertEquals(taggedBytes.size.toLong(), recovered.sizeBytes)
            assertArrayEquals(taggedBytes, read(recovered.reference))
            assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
        }
    }

    @Test
    fun privateFormalRecoverySealsReceiptBeforeCleanup() = runBlocking {
        withStorage(false) { assertFormalRecoverySealsReceipt() }
    }

    @Test
    fun safFormalRecoverySealsReceiptBeforeCleanup() = runBlocking {
        withStorage(true) { assertFormalRecoverySealsReceipt() }
    }

    @Test
    fun safSealReadbackFailureInvalidatesReplacedMetadataSnapshot() = runBlocking {
        withStorage(true) {
            val pending = commit()
            prepareTaggedAudio(pending)
            val root = ManagedDownloadStorage.resolveRootBlocking(context)
            val promoted = requireNotNull(ManagedDownloadStorage.promotePendingAudio(context, root, pending))
            ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
            val provider = DocumentsContract.buildDocumentUri(
                ManagedDownloadMigrationTestDocumentProvider.AUTHORITY,
                ManagedDownloadMigrationTestDocumentProvider.ROOT_ID
            )
            context.contentResolver.call(
                provider, ManagedDownloadMigrationTestDocumentProvider.PUBLICATION_READ_FAULT,
                "$fileName.npmeta.json", null
            )
            assertThrows(Exception::class.java) { ManagedDownloadStorage.sealAudioPublicationReceipt(context, root, promoted) }
            val counters = requireNotNull(context.contentResolver.call(
                provider, ManagedDownloadMigrationTestDocumentProvider.QUERY_COUNT, null, null
            ))
            assertEquals("the failure must follow the actual metadata replacement", 1, counters.getInt("publicationReadFaults"))
            assertNull("a replaced metadata URI must not survive failed readback", ManagedDownloadStorage.snapshotCacheStore.cachedSnapshot(context, restorePersisted = false))
            val recovered = DownloadCorePublicationCoordinator().promoteBeforePublication(context, song, pending)
            assertFalse(recovered.isPendingAudioWrite)
            assertEquals(referenceIdentity(promoted.reference), referenceIdentity(recovered.reference))
            assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
        }
    }

    @Test
    fun privateCorruptPendingReceiptCannotBeTreatedAsAbsent() = runBlocking {
        withStorage(false) {
            val pending = commit()
            prepareTaggedAudio(pending)
            val root = ManagedDownloadStorage.resolveRootBlocking(context)
            val promoted = requireNotNull(ManagedDownloadStorage.promotePendingAudio(context, root, pending))
            val receipt = File(pendingMetadataReference(fileName))
            val original = receipt.readBytes()
            receipt.writeText("{\"audioPublicationReceipt\":")
            assertThrows(IOException::class.java) { ManagedDownloadStorage.sealAudioPublicationReceipt(context, root, promoted) }
            assertTrue("failed sealing must retain the known pending receipt", receipt.isFile)
            receipt.writeBytes(original)
            assertFormalRecoveryAfterReceiptReadFault(pending, promoted)
        }
    }

    @Test
    fun safKnownPendingReceiptReadFailureCannotBeTreatedAsAbsent() = runBlocking {
        withStorage(true) {
            val pending = commit()
            prepareTaggedAudio(pending)
            val root = ManagedDownloadStorage.resolveRootBlocking(context)
            val promoted = requireNotNull(ManagedDownloadStorage.promotePendingAudio(context, root, pending))
            val receiptReference = pendingMetadataReference(fileName)
            val original = read(receiptReference)
            val provider = DocumentsContract.buildDocumentUri(
                ManagedDownloadMigrationTestDocumentProvider.AUTHORITY,
                ManagedDownloadMigrationTestDocumentProvider.ROOT_ID
            )
            context.contentResolver.call(provider, ManagedDownloadMigrationTestDocumentProvider.PUBLICATION_MISSING_READ, receiptReference, null)
            assertThrows(IOException::class.java) { ManagedDownloadStorage.sealAudioPublicationReceipt(context, root, promoted) }
            val counters = requireNotNull(context.contentResolver.call(provider, ManagedDownloadMigrationTestDocumentProvider.QUERY_COUNT, null, null))
            assertEquals(1, counters.getInt("publicationMissingReads"))
            assertArrayEquals("an unavailable known receipt must not be removed", original, read(receiptReference))
            assertFormalRecoveryAfterReceiptReadFault(pending, promoted)
        }
    }

    @Test
    fun safIncompleteTemporaryDirectoryDiscoveryCannotHideReceipt() = runBlocking {
        withStorage(true) { assertIncompleteReceiptEnumeration(temporaryChildren = false) }
    }

    @Test
    fun safIncompleteTemporaryChildrenCannotHideReceipt() = runBlocking {
        withStorage(true) { assertIncompleteReceiptEnumeration(temporaryChildren = true) }
    }

    @Test
    fun privateMetadataOnlyRetryReusesItsReservedName() = runBlocking {
        withStorage(false) { assertMetadataOnlyReservation(false) }
    }

    @Test
    fun safMetadataOnlyRetryReusesItsReservedName() = runBlocking {
        withStorage(true) { assertMetadataOnlyReservation(false) }
    }

    @Test
    fun privateMetadataOnlyDifferentOwnerKeepsItsReservedName() = runBlocking {
        withStorage(false) { assertMetadataOnlyReservation(true) }
    }

    @Test
    fun safMetadataOnlyDifferentOwnerKeepsItsReservedName() = runBlocking {
        withStorage(true) { assertMetadataOnlyReservation(true) }
    }

    @Test
    fun privateAtomicMoveCannotReplaceExistingTarget() = runBlocking {
        withStorage(false) {
            val pending = File(context.cacheDir, "owned.pending").apply { writeBytes(payload) }
            val original = byteArrayOf(1, 2, 3)
            val target = File(context.cacheDir, "unowned.mp3").apply { writeBytes(original) }
            assertThrows(IOException::class.java) {
                ManagedDownloadStorage.promoteFileTargetWithoutReplacement(pending, target, target.name)
            }
            assertArrayEquals(original, target.readBytes())
            assertArrayEquals(payload, pending.readBytes())
        }
    }

    private suspend fun Fixture.assertMetadataOnlyReservation(differentOwner: Boolean) {
        val receiptOwner = if (differentOwner) UUID.randomUUID().toString() else operationId
        val json = JSONObject().put("operationId", receiptOwner).put("stableKey", song.stableKey())
            .put("audioFileName", fileName).put("artifactState", "COMMITTING").put("downloadFinalized", false)
        assertTrue(ManagedDownloadStorage.writePendingAudioMetadata(context, fileName, json.toString(), receiptOwner))
        ManagedDownloadStorage.snapshotCacheStore.invalidate()
        ManagedDownloadStorage.treeChildRegistry.clear()
        val saved = commit()
        assertEquals(if (differentOwner) "Memories of Kindness (1).mp3" else fileName, saved.logicalName)
        assertArrayEquals(payload, read(saved.reference))
        assertEquals(receiptOwner, readPendingMetadata(fileName).getString("operationId"))
        val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        assertEquals(1, snapshot.pendingAudioEntries.size)
        assertEquals(operationId, ManagedDownloadStorage.metadataForAudioEntry(snapshot, saved)?.operationId)
    }

    @Test
    fun safBatchCommitKeepsCompleteCacheAndBoundsMetadataReads() = runBlocking {
        withStorage(true) {
            val provider = DocumentsContract.buildDocumentUri(
                ManagedDownloadMigrationTestDocumentProvider.AUTHORITY,
                ManagedDownloadMigrationTestDocumentProvider.ROOT_ID
            )
            repeat(32) { index ->
                commit(ownerOperationId = "batch-$index", ownerStableKey = "$index|netease|")
                assertTrue("complete snapshot lost after commit $index", requireNotNull(ManagedDownloadStorage.snapshotCacheStore.cachedSnapshot(
                    context, restorePersisted = false
                )).rootEntriesComplete)
            }
            val reads = requireNotNull(context.contentResolver.call(
                provider, ManagedDownloadMigrationTestDocumentProvider.QUERY_COUNT, null, null
            ))
            assertTrue("metadata reads must stay bounded per committed item: $reads", reads.getInt("metadataReads") <= 32 * 8)
            assertTrue("root queries must stay bounded per committed item: $reads", reads.getInt("count") <= 32 * 16)
            assertEquals(32, requireNotNull(ManagedDownloadStorage.snapshotCacheStore.cachedSnapshot(
                context, restorePersisted = false
            )).pendingAudioEntries.size)
        }
    }

    private suspend fun assertProcessDeathPublication(saf: Boolean) {
        val phase = InstrumentationRegistry.getArguments().getString("publicationPhase")
        require(phase == null || phase == "seed" || phase == "recover")
        withStorage(saf, phase = phase) {
            val marker = File(context.filesDir, "publication-phase.json")
            if (phase != "recover") {
                val pending = commit()
                marker.writeText(JSONObject().put("pid", Process.myPid())
                    .put("operationId", operationId).put("reference", pending.reference).toString())
            }
            if (phase == "seed") awaitProcessDeathAtSeedCheckpoint()
            if (phase != "seed") {
                val state = JSONObject(marker.readText())
                if (phase == "recover") assertFalse("recovery must run in another process", state.getInt("pid") == Process.myPid())
                val previousReference = state.getString("reference")
                val recovered = commit(ownerOperationId = state.getString("operationId"))
                assertEquals(referenceIdentity(previousReference), referenceIdentity(recovered.reference))
                assertArrayEquals(payload, read(recovered.reference))
                val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
                assertEquals(listOf(referenceIdentity(previousReference)), snapshot.pendingAudioEntries.map { referenceIdentity(it.reference) })
                assertTaggedPublication(recovered)
                val finalized = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
                assertTrue(finalized.pendingAudioEntries.isEmpty())
                assertEquals(1, finalized.audioEntries.size)
                assertEquals(state.getString("operationId"), ManagedDownloadStorage.metadataForAudioEntry(finalized, finalized.audioEntries.single())?.operationId)
            }
        }
    }

    private suspend fun Fixture.assertInterruptedOwnedPublication() {
        val pending = commit()
        prepareTaggedAudio(pending)
        val taggedBytes = read(pending.reference)
        val partialTarget = createUnownedFile(taggedBytes.copyOf(257))
        ManagedDownloadStorage.recordAudioPublicationTarget(
            context, ManagedDownloadStorage.resolveRootBlocking(context), pending, partialTarget,
            partialTarget.takeIf { it.startsWith("/") }?.let(::publicationFileIdentity)
        )
        ManagedDownloadStorage.snapshotCacheStore.invalidate()
        ManagedDownloadStorage.treeChildRegistry.clear()
        val promoted = DownloadCorePublicationCoordinator().promoteBeforePublication(context, song, pending)
        assertFalse("an interrupted copy with a matching receipt must resume", promoted.isPendingAudioWrite)
        assertEquals(referenceIdentity(partialTarget), referenceIdentity(promoted.reference))
        assertArrayEquals(taggedBytes, read(promoted.reference))
        assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
        val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        assertTrue(snapshot.pendingAudioEntries.isEmpty())
        assertEquals(operationId, ManagedDownloadStorage.metadataForAudioEntry(snapshot, promoted)?.operationId)
    }

    private suspend fun Fixture.assertFormalRecoverySealsReceipt() {
        val pending = commit()
        prepareTaggedAudio(pending)
        val root = ManagedDownloadStorage.resolveRootBlocking(context)
        val promoted = requireNotNull(ManagedDownloadStorage.promotePendingAudio(context, root, pending))
        val taggedBytes = read(promoted.reference)
        val recovered = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, promoted)).audio
        assertTrue(ManagedDownloadStorage.deletePendingAudioMetadata(context, fileName))
        ManagedDownloadStorage.snapshotCacheStore.invalidate()
        ManagedDownloadStorage.treeChildRegistry.clear()
        val metadataEntry = requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, recovered))
        val metadata = JSONObject(requireNotNull(ManagedDownloadStorage.readText(context, metadataEntry.reference)))
        assertTrue("formal recovery must seal its receipt before cleanup", metadata.has("audioPublicationReceipt"))
        val staleResult = DownloadCorePublicationCoordinator().promoteBeforePublication(context, song, pending)
        assertEquals(referenceIdentity(recovered.reference), referenceIdentity(staleResult.reference))
        assertArrayEquals(taggedBytes, read(staleResult.reference))
        assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
    }

    private suspend fun Fixture.assertFormalRecoveryAfterReceiptReadFault(
        pending: ManagedDownloadStorage.StoredEntry,
        promoted: ManagedDownloadStorage.StoredEntry
    ) {
        val recovered = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, promoted)).audio
        assertTrue(ManagedDownloadStorage.deletePendingAudioMetadata(context, fileName))
        val staleResult = DownloadCorePublicationCoordinator().promoteBeforePublication(context, song, pending)
        assertEquals(referenceIdentity(recovered.reference), referenceIdentity(staleResult.reference))
        assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
    }

    private suspend fun Fixture.assertIncompleteReceiptEnumeration(temporaryChildren: Boolean) {
        val pending = commit()
        prepareTaggedAudio(pending)
        val root = ManagedDownloadStorage.resolveRootBlocking(context)
        val promoted = requireNotNull(ManagedDownloadStorage.promotePendingAudio(context, root, pending))
        val receiptReference = pendingMetadataReference(fileName)
        val original = read(receiptReference)
        val provider = DocumentsContract.buildDocumentUri(
            ManagedDownloadMigrationTestDocumentProvider.AUTHORITY,
            ManagedDownloadMigrationTestDocumentProvider.ROOT_ID
        )
        val parent = if (temporaryChildren) {
            val tree = DocumentsContract.buildTreeDocumentUri(ManagedDownloadMigrationTestDocumentProvider.AUTHORITY, ManagedDownloadMigrationTestDocumentProvider.ROOT_ID)
            requireNotNull(requireNotNull(DocumentFile.fromTreeUri(context, tree)).findFile(".tmp")).uri
        } else provider
        ManagedDownloadStorage.treeChildRegistry.clear()
        context.contentResolver.call(provider, ManagedDownloadMigrationTestDocumentProvider.PUBLICATION_CHILDREN_FAULT, parent.toString(), null)
        val failure = runCatching { ManagedDownloadStorage.sealAudioPublicationReceipt(context, root, promoted) }.exceptionOrNull()
        val counters = requireNotNull(context.contentResolver.call(provider, ManagedDownloadMigrationTestDocumentProvider.QUERY_COUNT, null, null))
        assertEquals("the requested directory query must be incomplete exactly once", 1, counters.getInt("publicationChildrenFaults"))
        assertTrue("incomplete enumeration cannot authorize receipt cleanup", failure is IOException)
        assertArrayEquals(original, read(receiptReference))
        assertFormalRecoveryAfterReceiptReadFault(pending, promoted)
    }

    private suspend fun Fixture.assertPublicationReceiptSurvivesCleanup(staleMetadataCache: Boolean = false) {
        val pending = commit()
        prepareTaggedAudio(pending)
        val promoted = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, pending)).audio
        val taggedBytes = read(promoted.reference)
        assertTrue(ManagedDownloadStorage.deletePendingAudioMetadata(context, fileName))
        assertTrue("receipt cleanup must preserve the complete incremental snapshot", requireNotNull(
            ManagedDownloadStorage.snapshotCacheStore.cachedSnapshot(context, restorePersisted = false)
        ).rootEntriesComplete)
        val metadataEntry = requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, promoted))
        val metadata = JSONObject(requireNotNull(ManagedDownloadStorage.readText(context, metadataEntry.reference)))
        assertTrue("publication receipt must be sealed before temporary metadata is removed", metadata.has("audioPublicationReceipt"))
        metadata.remove("audioPublicationReceipt")
        if (staleMetadataCache) {
            val root = ManagedDownloadStorage.resolveRootBlocking(context) as ManagedDownloadRootHandle.TreeRoot
            hideMetadataFromTreeCache(root, metadataEntry.name)
        }
        assertTrue(ManagedDownloadStorage.saveMetadata(context, promoted, metadata.toString()))
        ManagedDownloadStorage.snapshotCacheStore.invalidate()
        ManagedDownloadStorage.treeChildRegistry.clear()
        val recovered = DownloadCorePublicationCoordinator().promoteBeforePublication(context, song, pending)
        assertFalse(recovered.isPendingAudioWrite)
        assertEquals(referenceIdentity(promoted.reference), referenceIdentity(recovered.reference))
        assertArrayEquals(taggedBytes, read(recovered.reference))
        assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
        metadata.put("operationId", "different-owner").put("stableKey", "5678|netease|")
        assertTrue(ManagedDownloadStorage.saveMetadata(context, promoted, metadata.toString()))
        val changedEntry = requireNotNull(ManagedDownloadStorage.findMetadataForAudio(context, promoted))
        val changedMetadata = JSONObject(requireNotNull(ManagedDownloadStorage.readText(context, changedEntry.reference)))
        assertFalse("publication ownership must not follow metadata for another operation", changedMetadata.has("audioPublicationReceipt"))
    }

    private suspend fun Fixture.assertLateUnknownTargetIsPreserved(differentBytes: Boolean = false, pendingMissing: Boolean = false) {
        val pending = commit()
        prepareTaggedAudio(pending)
        val taggedBytes = read(pending.reference)
        val unknownBytes = taggedBytes.copyOf().also { if (differentBytes) it[it.lastIndex] = (it.last() + 1).toByte() }
        val unknownReference = createUnownedFile(unknownBytes)
        if (pendingMissing) {
            if (pending.reference.startsWith("/")) assertTrue(File(pending.reference).delete())
            else assertEquals(1, context.contentResolver.delete(Uri.parse(pending.reference), null, null))
        }
        val result = DownloadCorePublicationCoordinator().promoteBeforePublication(context, song, pending)
        assertTrue("equal bytes cannot identify an externally created target as this operation", result.isPendingAudioWrite)
        assertEquals(referenceIdentity(pending.reference), referenceIdentity(result.reference))
        if (!pendingMissing) assertArrayEquals(taggedBytes, read(pending.reference))
        assertArrayEquals(unknownBytes, read(unknownReference))
        val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        assertEquals(if (pendingMissing) 0 else 1, snapshot.pendingAudioEntries.size)
        assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
    }

    private suspend fun Fixture.assertExistingFormalCoreReentry() {
        val pending = commit()
        val formal = requireNotNull(ManagedDownloadStorage.promoteCoreCommittedPendingAudio(
            context, pending, promotePendingMetadata = true
        ))
        assertFalse(formal.isPendingAudioWrite)
        ManagedDownloadStorage.snapshotCacheStore.invalidate()
        ManagedDownloadStorage.treeChildRegistry.clear()
        val reused = commit()
        assertEquals(referenceIdentity(formal.reference), referenceIdentity(reused.reference))
        assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
        assertArrayEquals(payload, read(formal.reference))
        assertTaggedPublication(reused)
    }

    private suspend fun Fixture.assertCoreRemainsPending() {
        val pending = commit()
        val result = DownloadCorePublicationCoordinator().promoteBeforePublication(context, song, pending)

        assertTrue("core-only audio must retain its pending name", result.isPendingAudioWrite)
        assertEquals(pending.reference, result.reference)
        assertArrayEquals(payload, read(result.reference))
        assertFalse("an untagged core must not appear under its final audio name", finalNames().contains(fileName))
        val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        val metadata = requireNotNull(ManagedDownloadStorage.metadataForAudioEntry(snapshot, pending))
        assertEquals(operationId, metadata.operationId)
        assertEquals(song.stableKey(), metadata.stableKey)
        assertFalse(metadata.downloadFinalized == true)
    }

    private suspend fun Fixture.assertCommitReentryReusesPending(coldCache: Boolean = false) {
        val first = commit()
        val initialSnapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        assertEquals(
            "the commit boundary must persist its own pending identity before writing audio",
            operationId,
            initialSnapshot.pendingMetadataByAudioName[fileName]?.operationId
        )
        if (coldCache) {
            ManagedDownloadStorage.snapshotCacheStore.invalidate()
            ManagedDownloadStorage.treeChildRegistry.clear()
        }
        val second = commit()

        assertEquals("retry must reuse the existing durable operation receipt", referenceIdentity(first.reference), referenceIdentity(second.reference))
        assertEquals(fileName, second.logicalName)
        assertArrayEquals(payload, read(first.reference))
        val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        assertEquals(listOf(referenceIdentity(first.reference)), snapshot.pendingAudioEntries.map { referenceIdentity(it.reference) })
        assertTrue(finalNames().none { it.endsWith(".mp3") })
    }

    private suspend fun Fixture.assertDifferentOwnerIsPreserved() {
        val first = commit()
        val otherOperation = UUID.randomUUID().toString()
        val second = commit(ownerOperationId = otherOperation, ownerStableKey = "5678|bilibili|")

        assertFalse(first.reference == second.reference)
        assertArrayEquals(payload, read(first.reference))
        assertArrayEquals(payload, read(second.reference))
        val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        val firstMetadata = requireNotNull(ManagedDownloadStorage.metadataForAudioEntry(snapshot, first))
        val secondMetadata = requireNotNull(ManagedDownloadStorage.metadataForAudioEntry(snapshot, second))
        assertEquals(operationId, firstMetadata.operationId)
        assertEquals(song.stableKey(), firstMetadata.stableKey)
        assertEquals(otherOperation, secondMetadata.operationId)
        assertEquals("5678|bilibili|", secondMetadata.stableKey)
    }

    private suspend fun Fixture.assertUnownedFileIsPreserved() {
        val original = byteArrayOf(7, 8, 9, 10)
        val reference = createUnownedFile(original)
        val saved = commit()

        assertArrayEquals(original, read(reference))
        assertArrayEquals(payload, read(saved.reference))
        assertTrue(saved.isPendingAudioWrite)
        assertEquals("Memories of Kindness (1).mp3", saved.logicalName)
        assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
        val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(
            context, forceRefresh = true, includeMetadataLessAudioForLegacyUpgrade = true
        )
        val unowned = snapshot.audioEntries.single {
            referenceIdentity(it.reference) == referenceIdentity(reference)
        }
        assertNull("collision metadata must not claim the unowned original", ManagedDownloadStorage.metadataForAudioEntry(snapshot, unowned))
    }

    private suspend fun Fixture.assertDifferentBytesArePreserved() {
        val first = commit()
        val differentBytes = payload.copyOf().also { it[it.lastIndex] = 5 }
        assertThrows(IOException::class.java) {
            runBlocking { commit(differentBytes) }
        }

        assertArrayEquals(payload, read(first.reference))
        val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        assertEquals(listOf(referenceIdentity(first.reference)), snapshot.pendingAudioEntries.map { referenceIdentity(it.reference) })
    }

    private suspend fun Fixture.assertTaggedPublication(existing: ManagedDownloadStorage.StoredEntry? = null) {
        val pending = existing ?: commit()
        prepareTaggedAudio(pending)
        val promoted = requireNotNull(ManagedDownloadStorage.promoteFinalizedPendingAudio(context, pending)).audio

        assertFalse(promoted.isPendingAudioWrite)
        val staleReferenceResult = DownloadCorePublicationCoordinator().promoteBeforePublication(context, song, pending)
        assertEquals(referenceIdentity(promoted.reference), referenceIdentity(staleReferenceResult.reference))
        assertEquals(listOf(fileName), finalNames().filter { it.endsWith(".mp3") })
        val descriptor = if (promoted.reference.startsWith("/")) {
            ParcelFileDescriptor.open(File(promoted.reference), ParcelFileDescriptor.MODE_READ_ONLY)
        } else {
            requireNotNull(context.contentResolver.openFileDescriptor(Uri.parse(promoted.reference), "r"))
        }
        descriptor.use {
            val tags = requireNotNull(TagLib.getMetadata(it.dup().detachFd(), false)).propertyMap
            assertEquals(song.name, tags["TITLE"]?.single())
            assertEquals(song.artist, tags["ARTIST"]?.single())
            assertEquals(song.stableKey(), tags["NERI_STABLE_KEY"]?.single())
        }
    }

    private suspend fun Fixture.prepareTaggedAudio(
        pending: ManagedDownloadStorage.StoredEntry,
        checkFinalName: Boolean = true
    ) {
        assertEquals(
            DownloadedAudioTagWriteOutcome.SUCCESS,
            DownloadedAudioTagWriter.write(context, pending, song, null, standardizedLyricEmbeddingEnabled = true)
        )
        if (checkFinalName && pending.isPendingAudioWrite) assertFalse(finalNames().contains(fileName))
        val metadata = JSONObject()
            .put("stableKey", song.stableKey())
            .put("songId", song.id)
            .put("name", song.name)
            .put("artist", song.artist)
            .put("audioFileName", fileName)
            .put("operationId", operationId)
            .put("downloadFinalized", true)
            .put("metadataEmbeddingState", "EMBEDDED_VERIFIED")
            .put("artifactState", "COMPLETE")
        assertTrue(ManagedDownloadStorage.saveMetadata(context, pending, metadata.toString()))
    }

    private fun referenceIdentity(reference: String): String {
        if (reference.startsWith("/")) return File(reference).canonicalPath
        val uri = Uri.parse(reference)
        return "${uri.authority}|${DocumentsContract.getDocumentId(uri)}"
    }

    private suspend fun withStorage(
        saf: Boolean,
        phase: String? = null,
        startupRecoveryLockHeld: Boolean = false,
        fileName: String = "Memories of Kindness.mp3",
        block: suspend Fixture.() -> Unit
    ) {
        suspend fun runFixture() {
            val base = InstrumentationRegistry.getInstrumentation().targetContext
            val previousDirectory = ManagedDownloadStorage.configuredDirectoryUri()
            val sessionName = if (phase == null) {
                UUID.randomUUID().toString()
            } else {
                "phase-v1-${if (saf) "saf" else "private"}"
            }
            val directory = File(base.cacheDir, "core-publication-$sessionName")
            if (phase == "recover") {
                check(File(directory, "files/publication-phase.json").isFile) {
                    "publication seed is missing"
                }
            } else {
                check(!directory.exists()) {
                    "unfinished publication fixture exists; recover it before reseeding"
                }
                check(directory.mkdirs())
            }
            val context = object : ContextWrapper(base) {
                override fun getApplicationContext(): Context = this

                override fun getExternalFilesDir(type: String?): File =
                    File(directory, type ?: "external").apply { mkdirs() }

                override fun getFilesDir(): File =
                    File(directory, "files").apply { mkdirs() }

                override fun getCacheDir(): File =
                    File(directory, "cache").apply { mkdirs() }
            }
            val providerUri = DocumentsContract.buildDocumentUri(
                ManagedDownloadMigrationTestDocumentProvider.AUTHORITY,
                ManagedDownloadMigrationTestDocumentProvider.ROOT_ID
            )
            val treeUri = DocumentsContract.buildTreeDocumentUri(
                ManagedDownloadMigrationTestDocumentProvider.AUTHORITY,
                ManagedDownloadMigrationTestDocumentProvider.ROOT_ID
            )
            if (saf && phase != "recover") {
                base.contentResolver.call(
                    providerUri,
                    ManagedDownloadMigrationTestDocumentProvider.RESET,
                    null,
                    null
                )
            }
            ManagedDownloadStorage.primeSettings(if (saf) treeUri.toString() else null, null)
            ManagedDownloadStorage.snapshotCacheStore.invalidate()
            ManagedDownloadStorage.treeChildRegistry.clear()
            try {
                val owner = if (phase == "recover") {
                    JSONObject(
                        File(context.filesDir, "publication-phase.json").readText()
                    ).getString("operationId")
                } else {
                    UUID.randomUUID().toString()
                }
                Fixture(context, if (saf) treeUri else null, owner, fileName).block()
            } finally {
                ManagedDownloadStorage.primeSettings(previousDirectory, null)
                ManagedDownloadStorage.snapshotCacheStore.invalidate()
                ManagedDownloadStorage.treeChildRegistry.clear()
                if (phase != "seed") {
                    if (saf) {
                        base.contentResolver.call(
                            providerUri,
                            ManagedDownloadMigrationTestDocumentProvider.RESET,
                            null,
                            null
                        )
                    }
                    directory.deleteRecursively()
                }
            }
        }
        if (startupRecoveryLockHeld) {
            runFixture()
        } else {
            GlobalDownloadManager.startupRecoveryState.startupRecoveryMutex.withLock {
                runFixture()
            }
        }
    }

    private class Fixture(
        val context: Context,
        private val treeUri: Uri?,
        val operationId: String,
        val fileName: String
    ) {
        val song = SongItem(
            id = 1234L, name = "Memories of Kindness", artist = "鹿乃", album = "Memories of Kindness",
            albumId = 0L, durationMs = 1300L, coverUrl = null, sourceStableKey = "1234|netease|"
        )
        val payload = ByteArray(417 * 50).apply {
            repeat(50) { frame ->
                byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0x64).copyInto(this, frame * 417)
            }
        }

        suspend fun commit(
            bytes: ByteArray = payload,
            ownerOperationId: String = operationId,
            ownerStableKey: String = song.stableKey(),
            mimeType: String = "audio/mpeg"
        ): ManagedDownloadStorage.StoredEntry {
            val working = File.createTempFile("core-", ".mp3", context.cacheDir).apply { writeBytes(bytes) }
            val pendingMetadata = JSONObject()
                .put("stableKey", ownerStableKey)
                .put("songId", song.id)
                .put("name", song.name)
                .put("artist", song.artist)
                .put("album", song.album)
                .put("audioFileName", fileName)
                .put("operationId", ownerOperationId)
                .put("downloadFinalized", false)
                .put("artifactState", "COMMITTING")
                .toString()
            return try {
                ManagedDownloadStorage.saveAudioFromTemp(
                    context = context, tempFile = working, fileName = fileName, mimeType = mimeType,
                    expectedSizeBytes = bytes.size.toLong(), transferSizeVerified = true,
                    pendingMetadataJson = pendingMetadata,
                    seedMetadataJson = JSONObject(pendingMetadata).put("artifactState", "CORE_COMMITTED").toString()
                )
            } finally {
                working.delete()
            }
        }

        fun read(reference: String): ByteArray = if (reference.startsWith("/")) {
            File(reference).readBytes()
        } else {
            requireNotNull(context.contentResolver.openInputStream(Uri.parse(reference))).use { it.readBytes() }
        }

        fun readPendingMetadata(audioName: String): JSONObject {
            return JSONObject(read(pendingMetadataReference(audioName)).toString(Charsets.UTF_8))
        }

        fun pendingMetadataReference(audioName: String): String {
            val name = "$audioName.npmeta.pending.json"
            return treeUri?.let { uri ->
                val root = requireNotNull(DocumentFile.fromTreeUri(context, uri))
                requireNotNull(requireNotNull(root.findFile(".tmp")).findFile(name)).uri.toString()
            } ?: File(privateRoot(), ".tmp/$name").absolutePath
        }

        fun hasPendingMetadata(audioName: String): Boolean {
            val name = "$audioName.npmeta.pending.json"
            return treeUri?.let { uri ->
                val root = requireNotNull(DocumentFile.fromTreeUri(context, uri))
                root.findFile(".tmp")?.findFile(name) != null
            } ?: File(privateRoot(), ".tmp/$name").isFile
        }

        fun finalNames(): List<String> = treeUri?.let { uri ->
            requireNotNull(DocumentFile.fromTreeUri(context, uri)).listFiles().mapNotNull { it.name }
        } ?: privateRoot().listFiles().orEmpty().map { it.name }

        fun createUnownedFile(bytes: ByteArray): String = treeUri?.let { uri ->
            val root = requireNotNull(DocumentFile.fromTreeUri(context, uri))
            val file = requireNotNull(root.createFile("application/octet-stream", fileName))
            requireNotNull(context.contentResolver.openOutputStream(file.uri)).use { it.write(bytes) }
            file.uri.toString()
        } ?: File(privateRoot().apply { mkdirs() }, fileName).apply { writeBytes(bytes) }.absolutePath

        private fun privateRoot() = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), ROOT_DIR_NAME)
    }
}
