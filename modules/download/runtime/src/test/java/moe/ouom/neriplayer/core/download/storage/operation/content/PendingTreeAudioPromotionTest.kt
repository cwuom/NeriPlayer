package moe.ouom.neriplayer.core.download.storage.operation.content

import android.app.Application
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.storage.backend.PieDocumentsProvider
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle.TreeRoot
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeMutationLocks
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class PendingTreeAudioPromotionTest {
    @get:Rule
    val directory = TemporaryFolder()

    @After
    fun tearDown() {
        ManagedDownloadStorage.directoryAccessForTest().clearTreeDirectoryCache()
    }

    @Test
    fun `retry verifies an already renamed document under the destination folder lock`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val card = PieDocumentsProvider.insert(directory.root)
        val root = TreeRoot(requireNotNull(DocumentFile.fromTreeUri(context, card.tree)))
        val target = card.file("Song.flac").apply { writeText("audio") }
        val uri = card.document(target.name)
        val pending = requireNotNull(DocumentFile.fromSingleUri(context, uri))
        var verifiedUnderFolderLock = false
        card.beforeQueryDocument = { id ->
            if (id == DocumentsContract.getDocumentId(uri)) {
                // 文件名锁不能升级为目录锁，只有原本持有目录锁时才能重入
                ManagedDownloadTreeMutationLocks.withEntryLock(root.tree.uri, target.name) {
                    ManagedDownloadTreeMutationLocks.withLock(root.tree.uri) {
                        verifiedUnderFolderLock = true
                    }
                }
            }
        }

        val recovered = try {
            ManagedDownloadStorage.treeAudioPromotionForTest().copyPendingTreeAudioWithoutReplacing(
                context, root, pending, "Song.flac.npdl_pending.op-1.pending", target.name,
                expectedSizeBytes = target.length(), fallbackLastModifiedMs = target.lastModified()
            )
        } finally {
            card.beforeQueryDocument = {}
        }

        assertEquals(uri.toString(), recovered?.reference)
        assertTrue(verifiedUnderFolderLock)
        assertEquals(listOf(target.name), card.file("").list().orEmpty().toList())
        assertEquals("audio", target.readText())
    }
}
