package moe.ouom.neriplayer.core.download.storage.migration

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.MigrationResult
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.FolderScanTestHarness
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationException
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCopyReceipt
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournal
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournalPhase.DIRECTORY_COMMITTED
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournalPhase.PLANNED
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementPlan
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationSourceEntry
import moe.ouom.neriplayer.core.download.storage.operation.content.storedEntryFromTreeChild
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class MigrationJournalRecoveryTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = FolderScanTestHarness(directory)
    private val card get() = harness.card
    private val source get() = File(harness.defaultFolder, "song.mp3")
    private val target get() = card.file(source.name)
    private lateinit var journal: ManagedMigrationReplacementJournal

    @Before
    fun setUp() {
        harness.setUp()
        card.renameWorks = true
    }

    @After
    fun tearDown() = harness.tearDown()

    @Test
    fun `directory callback sees a committed journal and a cleaned source`() = runBlocking {
        source.writeText("audio")
        var callbacks = 0

        val result = migrate {
            callbacks++
            assertFalse(source.exists())
            assertEquals(DIRECTORY_COMMITTED, journal.phase)
            assertTrue(journal.cleanupComplete)
            assertEquals(source.absolutePath, journal.cleanupReceipts.single().sourceReference)
            assertEquals("audio", target.readText())
        }

        assertEquals(1, callbacks)
        assertEquals(MigrationResult(1, 0), result)
    }

    @Test
    fun `directory write failure is retryable and keeps the committed file and receipts`() = runBlocking {
        source.writeText("audio")
        val writeFailure = IOException("settings unavailable")
        val receipts = mutableMapOf<String, ManagedMigrationCopyReceipt>()

        val failure = runCatching {
            migrate(
                onCopyReceipt = { receipts[it.sourceReference] = it },
                onInvalidated = { receipts.remove(it) }
            ) { throw writeFailure }
        }.exceptionOrNull()

        assertTrue(failure is ManagedDownloadMigrationException && failure.retryable)
        assertSame(writeFailure, failure?.cause)
        assertFalse(source.exists())
        assertEquals("audio", target.readText())
        assertEquals(DIRECTORY_COMMITTED, journal.phase)
        assertTrue(journal.cleanupComplete)
        val receipt = receipts.getValue(source.absolutePath)
        assertEquals(card.document(target.name).toString(), receipt.targetEntry.reference)
        assertEquals(receipt.targetEntry.reference, journal.cleanupReceipts.single().targetEntry.reference)
    }

    @Test
    fun `replaying a committed journal calls back once without copying again`() = runBlocking {
        source.writeText("audio")
        val original = migrate {}
        assertEquals(DIRECTORY_COMMITTED, journal.phase)
        source.writeText("new download")
        var callbacks = 0
        var creates = 0
        card.beforeCreate = { creates++ }

        val replay = migrate(
            persisted = journal,
            onCopyReceipt = { error("unexpected copy of ${it.sourceName}") }
        ) { callbacks++ }

        assertEquals(1, callbacks)
        assertEquals(0, creates)
        assertEquals(original, replay)
        assertEquals("audio", target.readText())
        assertEquals("new download", source.readText())
    }

    @Test
    fun `a missing source with an unresolved replacement stays in the journal for retry`() = runBlocking {
        val missing = ManagedMigrationSourceEntry(source.absolutePath, source.name, null, 5L, 100L)
        val deleted = missing.copy(
            sourceReference = File(harness.defaultFolder, "gone.mp3").absolutePath,
            sourceName = "gone.mp3"
        )
        val replacement = ManagedMigrationReplacementPlan(
            sourceReference = missing.sourceReference,
            groupIdentity = "song",
            subdirectory = null,
            targetName = target.name,
            targetEntry = storedEntryFromTreeChild(target.name, card.document(target.name).toString(), 5L, 100L, false),
            backupName = "song.mp3.bak"
        )
        val entries = listOf(deleted, missing)
        val planned = ManagedMigrationReplacementJournal(
            workId = "resume",
            fromDirectoryUri = null,
            toDirectoryUri = card.tree.toString(),
            backupNamespace = "resume",
            phase = PLANNED,
            replacements = listOf(replacement),
            targetNamesByReference = entries.associate { it.sourceReference to it.sourceName },
            sourceEntryCount = entries.size,
            sourceEntries = entries
        )
        val counts = mutableSetOf<Int>()

        val failure = runCatching {
            migrate(persisted = planned, onAudioCount = { counts += it }) { error("unexpected commit") }
        }.exceptionOrNull()

        assertTrue(failure is ManagedDownloadMigrationException && failure.retryable)
        assertEquals(PLANNED, journal.phase)
        assertEquals(listOf(replacement), journal.replacements)
        assertEquals(listOf(missing.sourceReference), journal.sourceEntries.map { it.sourceReference })
        assertEquals(mapOf(missing.sourceReference to target.name), journal.targetNamesByReference)
        assertEquals(1, journal.deletedSourceAudioCount)
        // 替换还没恢复时，不能发布扣除了已删除歌曲的新总数
        assertEquals(setOf(2), counts)
    }

    private suspend fun migrate(
        persisted: ManagedMigrationReplacementJournal? = null,
        onCopyReceipt: suspend (ManagedMigrationCopyReceipt) -> Unit = {},
        onInvalidated: suspend (String) -> Unit = {},
        onAudioCount: suspend (Int) -> Unit = {},
        onVerified: suspend () -> Unit
    ) = ManagedDownloadStorage.migrateManagedDownloads(
        context = harness.context,
        fromDirectoryUri = null,
        toDirectoryUri = card.tree.toString(),
        replacementJournalWorkId = "resume",
        persistedReplacementJournal = persisted,
        onReplacementJournalUpdated = { journal = it },
        onSourceAudioCountResolved = onAudioCount,
        onCopyReceipt = onCopyReceipt,
        onCopyReceiptInvalidated = onInvalidated,
        onTargetVerified = onVerified
    )
}
