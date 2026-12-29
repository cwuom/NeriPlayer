package moe.ouom.neriplayer.core.download.storage.operation

import androidx.core.net.toUri
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.FolderScanTestHarness
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.migration.copy.InputStreamManagedMigrationEntryReader
import moe.ouom.neriplayer.core.download.storage.migration.plan.CopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageMigrationReceipts
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import org.junit.After
import org.junit.Assert.assertEquals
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
class MigrationReceiptTargetIndexTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = FolderScanTestHarness(directory)
    private val card get() = harness.card
    private lateinit var root: ManagedDownloadRootHandle
    private val listings = AtomicInteger()

    @Before
    fun setUp() {
        harness.setUp()
        root = requireNotNull(ManagedDownloadStorage.resolveRootBlocking(harness.context, card.tree.toString()))
        card.afterListing = { listings.incrementAndGet() }
    }

    @After
    fun tearDown() {
        card.hiddenFromDirectQuery = null
        harness.tearDown()
    }

    @Test
    fun `a readable receipt refreshes the target size without listing the directory`() = runBlocking {
        val song = harness.copyToMigrationTree(null, "song.mp3")
        val target = card.file("song.mp3")
        target.appendText("more audio")

        val index = requireNotNull(indexFrom(song))

        assertEquals(target.length(), index.entryFor(null, target.name)?.sizeBytes)
        assertEquals(0, listings.get())
    }

    @Test
    fun `a failed document lookup recovers covers and lyrics from their own directories`() = runBlocking {
        val cover = harness.copyToMigrationTree(COVER_SUBDIRECTORY, "song.jpg")
        val lyric = harness.copyToMigrationTree(LYRIC_SUBDIRECTORY, "song.lrc")
        card.hiddenFromDirectQuery = cover.copiedEntry.reference.toUri()

        val index = requireNotNull(indexFrom(cover, lyric))

        assertTrue(listings.get() > 0)
        assertEquals(cover.copiedEntry.reference, index.entryFor(COVER_SUBDIRECTORY, "song.jpg")?.reference)
        assertEquals(lyric.copiedEntry.reference, index.entryFor(LYRIC_SUBDIRECTORY, "song.lrc")?.reference)
        assertTrue(index.rootEntriesByName.isEmpty())
    }

    private suspend fun indexFrom(vararg copies: CopiedMigrationEntry) =
        ManagedDownloadStorageMigrationReceipts(
            migrationEntryReader = InputStreamManagedMigrationEntryReader { context, entry ->
                context.contentResolver.openInputStream(entry.reference.toUri())
            },
            treeDirectories = ManagedDownloadStorage.treeDirectoriesForTest(),
            directoryAccess = ManagedDownloadStorage.directoryAccessForTest(),
            migrationScan = ManagedDownloadStorage.migrationScanForTest()
        ).buildMigrationTargetIndexFromReceipts(
            context = harness.context,
            targetRoot = root,
            entries = copies.map { it.original },
            persistedCopyReceipts = copies.associate { it.original.entry.reference to it.toCopyReceipt() },
            persistedTargetNames = copies.associate { it.original.entry.reference to it.copiedEntry.name }
        )
}
