package moe.ouom.neriplayer.core.download.storage.commit

import android.app.Application
import androidx.documentfile.provider.DocumentFile
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.backend.PieDocumentsProvider
import moe.ouom.neriplayer.core.download.storage.migration.plan.CopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class ManagedDownloadStorageCommitRecoveryTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var card: PieDocumentsProvider
    private val backupName = ".np-migration-backup-song"

    @Before
    fun insertCard() {
        card = PieDocumentsProvider.insert(temporary.newFolder("card"))
        card.renameWorks = true
    }

    @Test
    fun `directory recovery preserves an unrelated file occupying the target name`() {
        card.file("song.mp3").writeText("external")
        card.file(backupName).writeText("original")

        // 旧备份引用已失效，目录里仍能找到原文档，正式名字却已被占用
        val restored = restore(targetId = backupName, backupId = "stale")

        assertFalse(restored)
        assertEquals("external", card.file("song.mp3").readText())
        assertEquals("original", card.file(backupName).readText())
    }

    @Test
    fun `directory recovery rejects a backup whose current name differs from the receipt`() {
        card.file("renamed.mp3").writeText("external")
        val renamed = requireNotNull(DocumentFile.fromSingleUri(context, card.document("renamed.mp3")))
        // 目录还按旧名字返回文档，单独读取时才能看到新名字
        val parent = mock(DocumentFile::class.java)
        `when`(parent.uri).thenReturn(card.tree)
        `when`(parent.listFiles()).thenReturn(emptyArray())
        `when`(parent.findFile(backupName)).thenReturn(renamed)

        val restored = restore(targetId = "renamed.mp3", backupId = "stale", parent = parent)

        verify(parent).findFile(backupName)
        assertFalse(restored)
        assertFalse(card.file("song.mp3").exists())
        assertEquals("external", card.file("renamed.mp3").readText())
    }

    @Test
    fun `a missing target URI does not count as a successful recovery`() {
        card.file(backupName).writeText("original")

        val restored = restore(targetId = "song.mp3", backupId = backupName)

        assertFalse(restored)
        assertFalse(card.file("song.mp3").exists())
        assertEquals("original", card.file(backupName).readText())
    }

    private fun restore(
        targetId: String,
        backupId: String,
        parent: DocumentFile = requireNotNull(DocumentFile.fromTreeUri(context, card.tree))
    ): Boolean {
        fun entry(name: String, id: String): StoredEntry {
            val reference = card.document(id).toString()
            return StoredEntry(name, reference, reference, null, sizeBytes = 8L, lastModifiedMs = 0L)
        }
        val target = entry("song.mp3", targetId)
        val copied = CopiedMigrationEntry(
            original = ManagedMigrationEntry(null, target),
            copiedEntry = target,
            createdNew = false,
            replacementBackup = entry(backupName, backupId)
        )
        val registry = ManagedDownloadTreeChildRegistry(Long.MIN_VALUE, 0L, 0L) {}
        val directories = ManagedDownloadTreeDirectories(registry, "test") { _, _ -> error("unexpected delete") }
        val writer = ManagedDownloadStorageCommitWriter(registry, directories, "test")
        return writer.restoreMigrationReplacement(context, ManagedDownloadRootHandle.TreeRoot(parent), copied)
    }
}
