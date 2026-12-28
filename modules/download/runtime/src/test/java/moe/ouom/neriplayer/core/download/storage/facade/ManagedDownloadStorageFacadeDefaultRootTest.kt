package moe.ouom.neriplayer.core.download.storage.facade

import android.content.Context
import android.content.SharedPreferences
import androidx.documentfile.provider.DocumentFile
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.units.MEBIBYTE_BYTES
import moe.ouom.neriplayer.core.download.ManagedDownloadStartupRecovery
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.MigrationResult
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceException
import moe.ouom.neriplayer.core.download.storage.backend.FileStorageBackend
import moe.ouom.neriplayer.core.download.storage.backend.ManagedTemporaryWriteCleanupResult
import moe.ouom.neriplayer.core.download.storage.backend.ManagedTemporaryWriteCleanupSkipReason
import moe.ouom.neriplayer.core.download.storage.backend.PieDocumentsProvider
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadMetadataCodec
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationRequest
import moe.ouom.neriplayer.core.download.storage.migration.progress.ManagedDownloadMigrationProgressSession
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationCheckpointStore
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageAudioCommit
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageCoreMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageDeletion
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.rewritePendingMetadataAudioFileName
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSettings
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotBuilder
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotWarmup
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTerminalCleanup
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.canReuseCachedDownloadedMetadata
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.terminalTemporaryWriteCleanupExternalSignalRequiredCount
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootProbeResult
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootResolver
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadTreeDirectoryLocks
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotIndex
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.storage.StorageConfidence
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.download.storage.StorageWriteResult
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.any
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.invocation.Invocation
import org.robolectric.shadows.ShadowStatFs

@RunWith(AndroidJUnit4::class)
class ManagedDownloadStorageFacadeDefaultRootTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val storage = ManagedDownloadStorage
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var rootDir: File
    private val pending by lazy { CancelledDownloadCleanupTestSupport(context, rootDir) }

    @Before
    fun setUp() {
        rootDir = ManagedDownloadRootResolver.defaultRootDirectory(context).apply { mkdirs() }
    }

    /** Context-free invalidation: a context would schedule Room snapshot jobs that cannot open outside the app process. */
    @After
    fun tearDown() {
        storage.settingsForTest().updateDirectoryUri(null)
        storage.directoryAccessForTest().clearTreeDirectoryCache()
        storage.snapshotPublicationForTest().invalidateSnapshotCache()
    }

    @Test
    fun `a pending migration leaves the default root and snapshot untouched`() = checkDeferredStartup { prefs ->
        ManagedDownloadMigrationCheckpointStore(prefs).recordRequest(
            ManagedMigrationRequest(
                workId = "move-library", fromDirectoryUri = null, toDirectoryUri = UNGRANTED_TREE_URI,
                targetLabel = "Music", releasePreviousPermission = false, minimumSourceEntryCount = 1
            )
        )
    }

    @Test
    fun `an unreadable migration request prevents root creation cleanup and snapshot warmup`() = checkDeferredStartup { prefs ->
        check(prefs.edit().putString(ManagedDownloadMigrationCheckpointStore.ACTIVE_REQUEST_KEY, "{").commit())
    }

    private fun checkDeferredStartup(seed: (SharedPreferences) -> Unit) = runTest {
        val harness = DownloadClearTestHarness(directory)
        harness.setUp()
        val app = harness.context
        val prefs = app.getSharedPreferences(ManagedDownloadMigrationCheckpointStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
        val key = ManagedDownloadMigrationCheckpointStore.ACTIVE_REQUEST_KEY
        val previous = prefs.getString(key, null)
        try {
            seed(prefs)
            val root = ManagedDownloadRootResolver.defaultRootDirectory(app)
            val recovery = mock(ManagedDownloadStorageArtifactRecovery::class.java)
            val warmup = mock(ManagedDownloadStorageSnapshotWarmup::class.java)
            val cleanup = mock(ManagedDownloadStorageTerminalCleanup::class.java)
            val bootstrap = ManagedDownloadStorageBootstrap(
                migrationProgressSession = ManagedDownloadMigrationProgressSession(),
                settings = ManagedDownloadStorageSettings { root.absolutePath },
                snapshotScope = this,
                startupRecovery = ManagedDownloadStartupRecovery(),
                artifactRecovery = recovery,
                rootResolver = ManagedDownloadRootResolver(ManagedDownloadTreeDirectoryLocks()),
                snapshotWarmupOperations = warmup,
                terminalCleanup = cleanup
            )

            bootstrap.initialize(app)
            testScheduler.advanceUntilIdle()

            assertFalse(root.exists())
            verifyNoInteractions(recovery, cleanup, warmup)
        } finally {
            prefs.edit().putString(key, previous).commit()
            harness.tearDown()
        }
    }

    @Test
    fun `migration preserves unrelated files on both roots across repeated preflight`() = runTest {
        val card = PieDocumentsProvider.insert(File(context.cacheDir, "card"))
        val fileRoot = ManagedDownloadRootHandle.FileRoot(rootDir)
        val treeRoot = ManagedDownloadRootHandle.TreeRoot(requireNotNull(DocumentFile.fromTreeUri(context, card.tree)))
        val scan = storage.migrationScanForTest()
        val lookalikeName = "draft.mp3.npdl_pending.notes"
        for ((root, dir) in listOf(fileRoot to rootDir, treeRoot to card.file(""))) {
            val mixed = File(dir, ".tmp").apply { mkdirs() }
            val numbered = File(dir, ".tmp (1)").apply { mkdirs() }
            val owned = File(dir, ".tmp (2)").apply { mkdirs() }
            val recording = File(mixed, "recording.m4a").apply { writeText("keep") }
            val lookalike = File(mixed, lookalikeName).apply { writeText("notes") }
            val nested = File(numbered, "folder.mp3.npmeta.pending.json").apply { mkdirs() }
            val nestedAudio = File(nested, "song.mp3.npdl_pending.7").apply { writeText("nested") }
            val legacy = File(mixed, "song.mp3.npdl_pending.7").apply { writeText("old") }
            val metadata = File(numbered, "song.mp3.npmeta.pending (1).json").apply { writeText("{}") }
            File(owned, "song.mp3.npdl_pending.123e4567-e89b-12d3-a456-426614174000 (1).pending").writeText("new")
            File(owned, ".npdl_tmp_v2_0123456789abcdef_0123456789abcdef.pending.json").writeText("tmp")
            File(owned, ".npdl_tmp_v2_0123456789abcdef_0123456789abcdef (1).pending").writeText("tmp")

            scan.requireMigrationSourceHasNoPendingArtifacts(context, root)
            assertFalse(legacy.exists())
            assertFalse(metadata.exists())
            assertFalse(owned.exists())
            storage.directoryAccessForTest().clearTreeDirectoryCache()
            assertTrue(scan.discardMigrationTemporaryDirectory(context, root))
            assertTrue(scan.listMigrationSourceFiles(context, root).none { it.entry.name == recording.name })
            val target = scan.buildMigrationTargetIndex(context, root).rootEntriesByName
            assertFalse(target.containsKey(recording.name))
            assertFalse(target.containsKey(mixed.name))
            assertFalse(target.containsKey(numbered.name))
            assertEquals("keep", recording.readText())
            assertEquals("notes", lookalike.readText())
            assertEquals("nested", nestedAudio.readText())
        }
        val pending = storage.scanPendingDownloadArtifacts(context, useDefaultRootWhenDirectoryUriMissing = true)
        assertTrue(pending.isComplete)
        assertEquals(0, pending.migrationBlockingArtifactCount)
        val audio = storage.scanPendingAudioWrites(context, forceRefresh = true, useDefaultRootWhenDirectoryUriMissing = true)
        assertTrue(audio.isComplete)
        assertTrue(audio.entries.isEmpty())

        val live = File(rootDir, ".tmp/live.mp3.npdl_pending.9").apply { writeText("pending") }
        val snapshot = storage.buildDownloadLibrarySnapshot(
            context, forceRefresh = true, includeMetadataLessAudioForLegacyUpgrade = true
        )
        // 外部文件名也可能符合旧版短 token 规则，快照能读到它，迁移时仍要保留
        assertEquals(listOf(lookalikeName, live.name), snapshot.pendingAudioEntries.map { it.name }.sorted())
    }

    @Test
    fun `snapshot reads pending opus and legacy audio with metadata but skips directories`() = runTest {
        val temporary = File(rootDir, ".tmp").apply { mkdirs() }
        val opus = "new.opus.npdl_pending.123e4567-e89b-12d3-a456-426614174000.pending"
        val legacy = "old.mp3.npdl_pending.ab"
        File(temporary, opus).writeText("opus")
        File(temporary, legacy).writeText("legacy")
        File(temporary, "new.opus.npmeta.pending.json").writeText("""{"stableKey":"new","operationId":"op-new"}""")
        File(temporary, "old.mp3.npmeta.pending.json").writeText("""{"stableKey":"old","operationId":"op-old"}""")
        assertTrue(File(temporary, "folder.mp3.npdl_pending.7").mkdir())

        val snapshot = storage.buildDownloadLibrarySnapshot(
            context, forceRefresh = true, includeMetadataLessAudioForLegacyUpgrade = true
        )

        assertTrue(snapshot.rootEntriesComplete)
        assertEquals(listOf(opus, legacy), snapshot.pendingAudioEntries.map { it.name }.sorted())
        assertEquals("op-new", snapshot.pendingMetadataByAudioName["new.opus"]?.operationId)
        assertEquals("op-old", snapshot.pendingMetadataByAudioName["old.mp3"]?.operationId)
    }

    @Test
    fun `migration rechecks a SAF temporary directory after deleting the last pending file`() {
        val card = PieDocumentsProvider.insert(File(context.cacheDir, "card"))
        val tree = ManagedDownloadRootHandle.TreeRoot(requireNotNull(DocumentFile.fromTreeUri(context, card.tree)))
        val directory = card.file(".tmp").apply { mkdirs() }
        val pending = File(directory, "song.mp3.npdl_pending.7").apply { writeText("pending") }
        val recording = File(directory, "recording.m4a")
        card.afterDelete = { file ->
            if (file == pending) recording.writeText("keep")
        }

        assertTrue(storage.migrationScanForTest().discardMigrationTemporaryDirectory(context, tree))

        assertFalse(pending.exists())
        assertEquals("keep", recording.readText())
    }

    @Test
    fun `migration removes its own files next to one the provider does not describe`() {
        val card = PieDocumentsProvider.insert(File(context.cacheDir, "card"))
        val tree = ManagedDownloadRootHandle.TreeRoot(requireNotNull(DocumentFile.fromTreeUri(context, card.tree)))
        val directory = card.file(".tmp").apply { mkdirs() }
        val pending = File(directory, "song.mp3.npdl_pending.7").apply { writeText("pending") }
        val undescribed = File(directory, "other.mp3.npdl_pending.8").apply { writeText("unknown") }
        card.withoutType = setOf(undescribed.name)

        assertTrue(storage.migrationScanForTest().discardMigrationTemporaryDirectory(context, tree))

        assertFalse(pending.exists())
        assertEquals("unknown", undescribed.readText())
    }

    @Test
    fun `facade dispatches operations with the assembled file root`() = runTest {
        val song = SongItem(1L, "Facade smoke", "Artist", "Album", 0L, 0L, null)
        val missing = entry("Facade smoke.mp3")

        assertEquals("file:${rootDir.absolutePath}", storage.currentSnapshotCacheKey(context))
        assertTrue(storage.buildCandidateBaseNames(song).isNotEmpty())
        assertNull(storage.findCoverReferenceByAssetHash(context, null))
        assertNull(storage.commitCoverBytes(context, byteArrayOf(), "empty.png", "image/png"))
        val lyrics = storage.resolveLyricsBundleFromEntries(song, listOf(song.name), emptyList()) { null }
        assertNull(lyrics.lyric)
        assertNull(storage.readDownloadedMetadataFromRoot(context, missing, UNGRANTED_TREE_URI))
        assertTrue(storage.buildDeletePlans(context, emptyList()).isEmpty())
        assertEquals(StartupRecoveryResult(), storage.cleanupCancelledPendingDownloadArtifacts(context, emptyList()))
        assertEquals(MigrationResult(0, 0), storage.migrateManagedDownloads(context, null, null))

        val failure = runCatching {
            storage.saveAudioFromTemp(context, File(rootDir, "missing.tmp"), "Facade smoke.mp3", "audio/mpeg")
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("下载文件为空: missing.tmp", failure?.message)
    }

    @Test
    fun `document ids are known only when they equal the tree root id`() {
        assertTrue(isKnownManagedDownloadDocumentId(" primary:Music ", "primary:Music"))
        assertFalse(isKnownManagedDownloadDocumentId("primary:Music/Song.mp3", "primary:Music"))
        assertFalse(isKnownManagedDownloadDocumentId(" ", "primary:Music"))
        assertFalse(isKnownManagedDownloadDocumentId("primary:Music", null))
        assertFalse(isKnownManagedDownloadDocumentId("primary:Music", "  "))
    }

    @Test
    fun `transient pending metadata depends on finalization and artifact state`() {
        assertTrue(isKnownTransientPendingMetadata(DownloadedAudioMetadata(artifactState = " downloading ")))
        assertFalse(
            isKnownTransientPendingMetadata(
                DownloadedAudioMetadata(artifactState = "DOWNLOADING", downloadFinalized = true)
            )
        )
        assertFalse(isKnownTransientPendingMetadata(DownloadedAudioMetadata(artifactState = "COMPLETED")))
        assertFalse(isKnownTransientPendingMetadata(DownloadedAudioMetadata()))
    }

    @Test
    fun `cached metadata is reused only for an unchanged entry`() {
        val metadata = DownloadedAudioMetadata(stableKey = "1|Album|")
        val current = entry("Song.mp3", size = 10L, lastModified = 5L)

        assertTrue(canReuseCachedDownloadedMetadata(current, current, metadata))
        assertFalse(canReuseCachedDownloadedMetadata(current, current, null))
        assertFalse(canReuseCachedDownloadedMetadata(null, current, metadata))
        assertFalse(canReuseCachedDownloadedMetadata(current.copy(reference = "/other"), current, metadata))
        assertFalse(canReuseCachedDownloadedMetadata(current.copy(sizeBytes = 11L), current, metadata))
        assertFalse(
            canReuseCachedDownloadedMetadata(
                current.copy(lastModifiedMs = 0L), current.copy(lastModifiedMs = 0L), metadata
            )
        )
        assertFalse(canReuseCachedDownloadedMetadata(current.copy(lastModifiedMs = 6L), current, metadata))
    }

    @Test
    fun `unreadable metadata marks the matching pending artifacts`() {
        val pendingAudio = entry("Song.mp3.npdl_pending.op-1.pending")
        val pendingMetadata = entry("Song.mp3.npmeta.pending.json")
        val otherPending = entry("Other.mp3.npdl_pending.op-2.pending")
        val brokenMetadata = entry("Song.mp3.npmeta.json")
        val pending = listOf(pendingAudio, pendingMetadata, otherPending)
        val unreadable = setOf(brokenMetadata.reference)

        assertEquals(
            setOf(pendingAudio.reference, pendingMetadata.reference),
            storage.resolveUnreadablePendingArtifactReferences(pending, listOf(brokenMetadata), unreadable)
        )
        assertTrue(storage.resolveUnreadablePendingArtifactReferences(emptyList(), listOf(brokenMetadata), unreadable).isEmpty())
        assertTrue(storage.resolveUnreadablePendingArtifactReferences(pending, emptyList(), unreadable).isEmpty())
        assertTrue(storage.resolveUnreadablePendingArtifactReferences(pending, listOf(brokenMetadata), emptySet()).isEmpty())
        assertTrue(
            storage.resolveUnreadablePendingArtifactReferences(pending, listOf(entry("notes.txt")), setOf("/library/notes.txt"))
                .isEmpty()
        )
    }

    @Test
    fun `pending metadata rename rejects unsafe names and malformed payloads`() {
        val rewritten = rewritePendingMetadataAudioFileName("""{"stableKey":"1"}""", "Song.flac")
        assertEquals("Song.flac", JSONObject(rewritten!!).getString("audioFileName"))
        assertEquals("1", JSONObject(rewritten).getString("stableKey"))

        listOf("", " Song.flac", ".", "..", "a/b.flac", "a\\b.flac").forEach { unsafe ->
            assertNull(unsafe, rewritePendingMetadataAudioFileName("{}", unsafe))
        }
        assertNull(rewritePendingMetadataAudioFileName("{broken", "Song.flac"))
    }

    @Test
    fun `terminal cleanup needs external signals only for permission or scope failures`() {
        val completed = ManagedTemporaryWriteCleanupResult.Completed(
            deletedCount = 1,
            missingCount = 0,
            retainedActiveCount = 0,
            failures = listOf(
                StorageMutationResult.PermissionLost,
                StorageMutationResult.OutOfScope,
                StorageMutationResult.ProviderFailure(IllegalStateException())
            )
        )
        assertEquals(2, terminalTemporaryWriteCleanupExternalSignalRequiredCount(completed, 5))

        fun skipped(confidence: StorageConfidence) = ManagedTemporaryWriteCleanupResult.Skipped(
            ManagedTemporaryWriteCleanupSkipReason.IncompleteDirectory(confidence)
        )
        assertEquals(3, terminalTemporaryWriteCleanupExternalSignalRequiredCount(skipped(StorageConfidence.PermissionLost), 3))
        assertEquals(1, terminalTemporaryWriteCleanupExternalSignalRequiredCount(skipped(StorageConfidence.OutOfScope), 0))
        assertEquals(0, terminalTemporaryWriteCleanupExternalSignalRequiredCount(skipped(StorageConfidence.Complete), 3))
        assertEquals(0, terminalTemporaryWriteCleanupExternalSignalRequiredCount(skipped(StorageConfidence.Missing), 3))
        assertEquals(
            0,
            terminalTemporaryWriteCleanupExternalSignalRequiredCount(
                skipped(StorageConfidence.ProviderFailure(IllegalStateException())), 3
            )
        )
        assertEquals(
            0,
            terminalTemporaryWriteCleanupExternalSignalRequiredCount(
                ManagedTemporaryWriteCleanupResult.Skipped(ManagedTemporaryWriteCleanupSkipReason.TargetParentMismatch), 3
            )
        )
    }

    @Test
    fun `default root is reported accessible without a configured tree`() = runTest {
        assertEquals(ManagedDownloadRootProbeResult.Accessible, storage.probeStorageRoot(context))
        assertTrue(storage.isStorageRootResolvable(context))
    }

    @Test
    fun `configured tree without persisted permission is unavailable but keeps its identity`() = runTest {
        assertEquals("file:${rootDir.absolutePath}", storage.currentSnapshotRootKey(context))

        storage.settingsForTest().updateDirectoryUri(UNGRANTED_TREE_URI)

        assertEquals(ManagedDownloadRootProbeResult.Unavailable, storage.probeStorageRoot(context))
        val treeKey = storage.currentSnapshotRootKey(context)
        assertTrue(treeKey.startsWith("tree:"))
        assertEquals(storage.settingsForTest().snapshotCacheKey(context), treeKey)
    }

    @Test
    fun `operation source directories resolve to root keys only when usable`() = runTest {
        assertNull(storage.snapshotRootKeyForOperation(context, UNGRANTED_TREE_URI))
        assertEquals(
            "file:${rootDir.absolutePath}",
            storage.snapshotRootKeyForOperation(context, " ", useDefaultRootWhenDirectoryUriMissing = true)
        )
        assertEquals("file:${rootDir.absolutePath}", storage.snapshotRootKeyForOperation(context))

        val audio = StoredEntry("Song.mp3", "/x", "/x", null, 1L, 0L)
        assertNull(storage.readDownloadedMetadataFromRoot(context, audio, directoryUri = UNGRANTED_TREE_URI))
    }

    @Test
    fun `an unavailable operation tree counts distinct requests and preserves default root files`() = runTest {
        val (audio, metadata) = pending.writePendingPair()

        val result = storage.cleanupCancelledPendingDownloadArtifacts(
            context, pending.operations(), directoryUri = " $UNGRANTED_TREE_URI "
        )

        assertEquals(StartupRecoveryResult(failedCount = 2), result)
        assertTrue(audio.exists())
        assertTrue(metadata.exists())
    }

    @Test
    fun `a migration from the default root clears its files and leaves the temporary folder alone`() = runTest {
        val (audio, metadata) = pending.writePendingPair(rootDir)
        val temporary = pending.writePendingPair()
        storage.settingsForTest().updateDirectoryUri(UNGRANTED_TREE_URI)

        val result = pending.cancelledCleanup().cleanupCancelledPendingDownloadArtifacts(
            context, "key", "op", directoryUri = " ", useDefaultRootWhenDirectoryUriMissing = true
        )

        assertEquals(StartupRecoveryResult(cleanedCount = 2), result)
        assertFalse(audio.exists())
        assertFalse(metadata.exists())
        assertTrue(temporary.toList().all(File::exists))
    }

    @Test
    fun `cancellation during root enumeration propagates to the cleanup caller`() = runTest {
        val directories = mock(ManagedDownloadTreeDirectories::class.java)
        `when`(directories.refreshRootEntries(context, ManagedDownloadRootHandle.FileRoot(rootDir)))
            .thenThrow(CancellationException("cancel enumeration"))

        val failure = runCatching {
            pending.cancelledCleanup(directories).cleanupCancelledPendingDownloadArtifacts(context, "key", "op")
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals("cancel enumeration", failure?.message)
    }

    @Test
    fun `permission loss during enumeration reports each distinct cancelled operation`() = runTest {
        val directories = mock(ManagedDownloadTreeDirectories::class.java)
        val root = ManagedDownloadRootHandle.FileRoot(rootDir)
        `when`(directories.refreshRootEntries(context, root)).thenThrow(SecurityException("permission lost"))

        val result = pending.cancelledCleanup(directories).cleanupCancelledPendingDownloadArtifacts(context, pending.operations())

        verify(directories).refreshRootEntries(context, root)
        assertEquals(StartupRecoveryResult(failedCount = 2), result)
    }

    @Test
    fun `unconfirmed audio deletion retains its pending metadata for recovery`() = runTest {
        val (audio, metadata) = pending.writePendingPair()
        val cleanup = pending.cancelledCleanup { file -> file != audio }

        val result = cleanup.cleanupCancelledPendingDownloadArtifacts(context, "key", "op")

        assertEquals(StartupRecoveryResult(failedCount = 2, failedStableKeys = setOf("key")), result)
        assertTrue(audio.exists())
        assertTrue(metadata.exists())
    }

    @Test
    fun `audio cleanup is journaled before the pending audio is deleted`() = runTest {
        val (audio, metadata) = pending.writePendingPair()
        var recorded = emptySet<String>()
        val cleanup = pending.cancelledCleanup { file ->
            if (file == audio && audio.exists()) recorded = pending.journalNames()
            true
        }

        val result = cleanup.cleanupCancelledPendingDownloadArtifacts(context, "key", "op")

        assertEquals(2, result.cleanedCount)
        assertTrue(audio.name in recorded)
        assertFalse(metadata.name in recorded)
    }

    @Test
    fun `metadata cleanup is journaled after audio deletion and before metadata deletion`() = runTest {
        val (audio, metadata) = pending.writePendingPair()
        var recorded = emptySet<String>()
        val cleanup = pending.cancelledCleanup { file ->
            if (file == metadata && !audio.exists() && metadata.exists()) recorded = pending.journalNames()
            true
        }

        val result = cleanup.cleanupCancelledPendingDownloadArtifacts(context, "key", "op")

        assertEquals(2, result.cleanedCount)
        assertTrue(metadata.name in recorded)
    }

    @Test
    fun `targeted cleanup reads only metadata related to pending files`() = runTest {
        val expected = pending.pendingMetadataBesideUnrelatedSong()
        val metadata = spy(storage.metadataForTest())

        val result = pending.cancelledCleanup(metadata = metadata)
            .cleanupCancelledPendingDownloadArtifacts(context, "key", "op")

        assertOnlyMetadataRead(metadata, expected)
        assertEquals(2, result.cleanedCount)
    }

    @Test
    fun `orphan cleanup reads only metadata related to pending files`() = runTest {
        val expected = pending.pendingMetadataBesideUnrelatedSong()
        val metadata = spy(storage.metadataForTest())

        val result = pending.cancelledCleanup(metadata = metadata).cleanupUnownedPendingDownloadArtifactsForClear(context)

        assertOnlyMetadataRead(metadata, expected)
        assertEquals(2, result.cleanedCount)
    }

    private suspend fun assertOnlyMetadataRead(metadata: ManagedDownloadStorageMetadata, expected: StoredEntry) {
        val batches = ArgumentCaptor.captor<Collection<StoredEntry>>()
        verify(metadata, atLeastOnce()).parseDownloadedAudioMetadataEntriesBatch(
            any(Context::class.java) ?: context, batches.capture() ?: emptyList()
        )
        assertEquals(setOf(expected), batches.allValues.flatten().toSet())
    }

    @Test
    fun `overlapping commits of the same operation share one pending file in the temporary folder`() = runTest {
        val harness = DownloadClearTestHarness(directory)
        harness.setUp()
        try {
            val app = harness.context
            val root = storage.rootResolverForTest().createDefaultRoot(app).dir
            val release = CompletableDeferred<Unit>()
            var writes = 0
            val commit = audioCommit { folder ->
                val files = FileStorageBackend(folder)
                mock(FileStorageBackend::class.java) { call ->
                    @Suppress("UNCHECKED_CAST")
                    val next = (call as Invocation).rawArguments.last() as Continuation<StorageWriteResult>
                    suspend {
                        writes++
                        release.await()
                        files.writeRecoverable(call.getArgument(0), call.getArgument<Long?>(1), call.getArgument(2))
                    }.startCoroutineUninterceptedOrReturn(next)
                }
            }
            fun submit(name: String) = async(start = CoroutineStart.UNDISPATCHED) {
                commit.saveAudioFromTempBlocking(
                    app, harness.workingFile(name), "Song.mp3", "audio/mpeg", null, false,
                    seedMetadataJson = """{"stableKey":"song","operationId":"transfer","name":"Song"}""",
                    pendingMetadataJson = null
                )
            }

            val first = submit("first")
            assertEquals(1, writes)
            val retry = submit("retry")
            release.complete(Unit)
            val audio = File(first.await().reference)

            assertEquals(audio.absolutePath, retry.await().reference)
            assertEquals(1, writes)
            assertEquals(File(root, ".tmp"), audio.parentFile)
            assertEquals("partial", audio.readText())
            assertEquals(listOf(audio), root.walkTopDown().filter { it.extension == "pending" }.toList())
        } finally {
            harness.tearDown()
        }
    }

    private fun audioCommit(backend: (File) -> FileStorageBackend): ManagedDownloadStorageAudioCommit {
        val cache = storage.snapshotCacheStoreForTest()
        val registry = storage.treeChildRegistryForTest()
        val directories = storage.treeDirectoriesForTest()
        val access = storage.directoryAccessForTest()
        val metadata = storage.metadataForTest()
        val receipt = storage.publicationReceiptForTest()
        val publication = storage.snapshotPublicationForTest()
        val temporary = ManagedDownloadStorageTemporaryRoot(registry, directories)
        val deletion = mock(ManagedDownloadStorageDeletion::class.java)
        val core = ManagedDownloadStorageCoreMetadata(
            cache, registry, directories, ManagedDownloadStorageCommitWriter(registry, directories, "Commit"),
            deletion, access, metadata, receipt, publication, temporary, ManagedDownloadMetadataCodec
        )
        val builder = ManagedDownloadStorageSnapshotBuilder(
            Any(), cache, directories, access, metadata, temporary, ManagedDownloadSnapshotIndex
        )
        return ManagedDownloadStorageAudioCommit(
            cache, registry, core, deletion, access, metadata, receipt, builder,
            publication, temporary, backend, ManagedDownloadMetadataCodec
        )
    }

    @Test
    fun `small audio and metadata commit with twenty MiB free and preserve the sixteen MiB floor`() = runTest {
        val root = rootDir.canonicalFile
        val blocksPerMiB = (MEBIBYTE_BYTES / ShadowStatFs.BLOCK_SIZE).toInt()
        val audio = ByteArray(MEBIBYTE_BYTES.toInt()) { 7 }
        val source = File(context.cacheDir, "small.tmp").apply { writeBytes(audio) }
        val metadata = """{"stableKey":"small","operationId":"op-small","artifactState":"CORE_COMMITTED"}"""
        val totalBlocks = 20 * blocksPerMiB
        ShadowStatFs.registerStats(root, totalBlocks, totalBlocks, totalBlocks)
        try {
            val pending = storage.saveAudioFromTemp(
                context, source, "small.mp3", "audio/mpeg", expectedSizeBytes = source.length(),
                seedMetadataJson = metadata
            )
            assertArrayEquals(audio, File(pending.reference).readBytes())
            for (path in listOf(".tmp/small.mp3.npmeta.pending.json", "small.mp3.npmeta.json")) {
                assertEquals("op-small", JSONObject(File(root, path).readText()).getString("operationId"))
            }

            ShadowStatFs.registerStats(root, totalBlocks, 16 * blocksPerMiB, 16 * blocksPerMiB)
            source.writeBytes(audio)
            val failure = runCatching {
                storage.saveAudioFromTemp(context, source, "other.mp3", "audio/mpeg")
            }.exceptionOrNull()
            val spaceError = generateSequence(failure) { it.cause }
                .filterIsInstance<DownloadStorageSpaceException>().firstOrNull()
            assertEquals(MEBIBYTE_BYTES, spaceError?.requestedBytes)
            assertArrayEquals(audio, source.readBytes())
        } finally {
            ShadowStatFs.unregisterStats(root)
        }
    }

    @Test
    fun `cancelling pending audio releases only its own root name`() = runTest {
        val registry = storage.treeChildRegistryForTest()
        val name = "Cancelled.mp3"
        val pending = storage.saveAudioFromTemp(
            context, File(context.cacheDir, "audio.tmp").apply { writeText("audio") },
            name, "audio/mpeg",
            pendingMetadataJson = """{"stableKey":"key","operationId":"op","artifactState":"DOWNLOADING"}"""
        )
        assertTrue(pending.isPendingAudioWrite)
        assertEquals(name, pending.logicalName)
        registry.forgetDeletedReferences(setOf(File(rootDir, ".tmp/$name.npdl_pending.old.pending").absolutePath))
        assertEquals("Cancelled (1).mp3", registry.reserveUniqueFileChildName(rootDir, name))

        val cleanup = storage.cleanupCancelledPendingDownloadArtifacts(context, "key", "op")

        assertEquals(0, cleanup.failedCount)
        assertFalse(File(pending.reference).exists())
        assertFalse(File(rootDir, ".tmp/$name.npmeta.pending.json").exists())
        assertEquals(name, registry.reserveUniqueFileChildName(rootDir, name))
        assertEquals("Cancelled (2).mp3", registry.reserveUniqueFileChildName(rootDir, name))
    }

    @Test
    fun `pending metadata is written to the temporary root and read back`() = runTest {
        val json = """{"stableKey":"1|Album|","name":"Song","operationId":"op-1"}"""
        val pendingAudio = StoredEntry("Song.mp3.npdl_pending.op-1.pending", "/x", "/x", null, 0L, 0L)

        assertTrue(storage.writePendingAudioMetadata(context, "Song.mp3", json, operationId = "op-1"))
        val written = File(rootDir, ".tmp/Song.mp3.npmeta.pending.json")
        assertEquals(json, written.readText())

        val read = storage.readDownloadedMetadataFromRoot(
            context, pendingAudio, directoryUri = null,
            preferPendingMetadata = true, useDefaultRootWhenDirectoryUriMissing = true
        )
        assertEquals("1|Album|", read?.stableKey)
        assertEquals("Song", read?.name)

        assertFalse(storage.deletePendingAudioMetadata(context, "  "))
        assertTrue(written.exists())
    }

    @Test
    fun `formal metadata is read from the default root when no source directory is given`() = runTest {
        val audioFile = File(rootDir, "Song.mp3").apply { writeText("audio") }
        File(rootDir, "Song.mp3.npmeta.json").writeText("""{"stableKey":"1|Album|","name":"Song"}""")
        val audio = StoredEntry(audioFile.name, audioFile.absolutePath, audioFile.absolutePath, audioFile.absolutePath, 5L, 1L)

        val read = storage.readDownloadedMetadataFromRoot(
            context, audio, directoryUri = null, useDefaultRootWhenDirectoryUriMissing = true
        )
        assertEquals("Song", read?.name)
        val preferPending = storage.readDownloadedMetadataFromRoot(
            context, audio, directoryUri = null, preferPendingMetadata = true, useDefaultRootWhenDirectoryUriMissing = true
        )
        assertEquals("1|Album|", preferPending?.stableKey)
        assertEquals("Song", storage.readDownloadedMetadataFromRoot(context, audio, directoryUri = null)?.name)
        assertNull(
            storage.readDownloadedMetadataFromRoot(
                context, audio.copy(name = "Other.mp3"), directoryUri = null, useDefaultRootWhenDirectoryUriMissing = true
            )
        )
    }

    @Test
    fun `readable content requires a non directory entry with bytes`() = runTest {
        val audio = File(rootDir, "Song.mp3").apply { writeText("audio") }
        val empty = File(rootDir, "Empty.mp3").apply { writeText("") }

        assertTrue(storage.hasReadableContent(context, fileEntry(audio)))
        assertTrue(storage.hasReadableContent(context, fileEntry(audio).copy(sizeBytes = 0L)))
        assertFalse(storage.hasReadableContent(context, fileEntry(empty)))
        assertFalse(storage.hasReadableContent(context, fileEntry(audio).copy(isDirectory = true)))
        assertFalse(storage.hasReadableContent(context, fileEntry(File(rootDir, "Missing.mp3")).copy(sizeBytes = 3L)))
    }

    private fun entry(name: String, size: Long = 0L, lastModified: Long = 0L): StoredEntry {
        val path = "/library/$name"
        return StoredEntry(name, path, path, path, size, lastModified)
    }

    private fun fileEntry(file: File): StoredEntry {
        return StoredEntry(file.name, file.absolutePath, file.absolutePath, file.absolutePath, file.length(), file.lastModified())
    }

    private companion object {
        const val UNGRANTED_TREE_URI = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
    }
}
