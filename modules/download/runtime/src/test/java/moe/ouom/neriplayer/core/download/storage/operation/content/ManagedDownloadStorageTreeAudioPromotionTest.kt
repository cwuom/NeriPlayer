package moe.ouom.neriplayer.core.download.storage.operation.content

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.core.download.storage.backend.PieDocumentsProvider
import moe.ouom.neriplayer.core.download.storage.backend.SafStorageBackend
import moe.ouom.neriplayer.core.download.storage.backend.StorageBackend
import moe.ouom.neriplayer.core.download.storage.backend.TrustedManagedRef
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadTreeFileCommitter
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.data.model.download.storage.StorageLookupResult
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ManagedDownloadStorageTreeAudioPromotionTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private lateinit var card: PieDocumentsProvider
    private lateinit var parent: DocumentFile
    private lateinit var pending: DocumentFile

    @Before
    fun preparePendingAudio() {
        card = PieDocumentsProvider.insert(temporary.newFolder("card"))
        card.file("song.tmp").writeText("music")
        parent = requireNotNull(DocumentFile.fromTreeUri(context, card.tree))
        pending = requireNotNull(DocumentFile.fromSingleUri(context, card.document("song.tmp")))
    }

    private val committer = mock(ManagedDownloadTreeFileCommitter::class.java)
    private val registry = ManagedDownloadTreeChildRegistry(0L, 0L, 0L) { throw it }
    private val lengthVerifier = ManagedDownloadTreeFileCommitter("Promotion", ::verifyDocumentCommittedLength)

    private fun promotion(
        backend: StorageBackend,
        deletion: ManagedDownloadStorageDeletion = mock(ManagedDownloadStorageDeletion::class.java),
        receipt: ManagedDownloadStoragePublicationReceipt = mock(ManagedDownloadStoragePublicationReceipt::class.java),
        verifier: ManagedDownloadTreeFileCommitter = committer
    ) = ManagedDownloadStorageTreeAudioPromotion(
        registry,
        verifier,
        deletion,
        receipt,
        mock(ManagedDownloadStorageSnapshotPublication::class.java),
        mock(ManagedDownloadStorageTemporaryRoot::class.java)
    ) { backend }

    @Test
    fun `a verified target without its pending source uses the length after tagging`() {
        val root = ManagedDownloadRootHandle.TreeRoot(parent)
        val target = card.document("song.mp3")
        check(card.file("song.tmp").delete())
        card.file("song.mp3").writeText("tagged music")
        val receipt = mock(ManagedDownloadStoragePublicationReceipt::class.java)
        `when`(receipt.isVerifiedAudioPublicationTarget(
            context, root, "song.tmp", "song.mp3", target.toString(), null
        )).thenReturn(true)
        val recovery = promotion(SafStorageBackend(context), receipt = receipt, verifier = lengthVerifier)

        val entry = recovery.reconcileExistingTreePromotionTargetLocked(
            context, root, registry.treeChildrenForWrite(context, parent), target,
            pendingUri = null, pendingName = "song.tmp", pendingParent = null, finalName = "song.mp3",
            expectedSizeBytes = 5L, fallbackLastModifiedMs = 0L
        )

        assertEquals(target.toString(), entry?.reference)
        assertEquals(card.file("song.mp3").length(), entry?.sizeBytes)
        assertEquals("tagged music", card.file("song.mp3").readText())
    }

    @Test
    fun `a full length copy rejected by its receipt keeps the source and discards the target`() = runBlocking {
        val receipt = mock(ManagedDownloadStoragePublicationReceipt::class.java)
        var checkedContent: String? = null
        `when`(receipt.isVerifiedAudioPublicationTarget(
            context, ManagedDownloadRootHandle.TreeRoot(parent), "song.tmp", "song.mp3",
            card.document("song.mp3").toString(), pending.uri.toString()
        )).thenAnswer {
            checkedContent = card.file("song.mp3").readText()
            checkedContent == card.file("song.tmp").readText()
        }

        assertRejectedCopy("other", lengthVerifier, receipt)

        assertEquals("other", checkedContent)
    }

    @Test
    fun `a short provider stream discards the partial target and keeps the complete pending audio`() = runBlocking {
        assertRejectedCopy("mu", committer, mock(ManagedDownloadStoragePublicationReceipt::class.java))
        verifyNoInteractions(committer)
    }

    private suspend fun assertRejectedCopy(
        content: String,
        verifier: ManagedDownloadTreeFileCommitter,
        receipt: ManagedDownloadStoragePublicationReceipt
    ) {
        val backend = object : StorageBackend by SafStorageBackend(context) {
            override suspend fun <T> read(
                reference: StorageReference,
                block: suspend (InputStream) -> T
            ): StorageLookupResult<T> = StorageLookupResult.Found(block(content.byteInputStream()))
        }
        val deleted = mutableListOf<String>()
        val deletion = mock(ManagedDownloadStorageDeletion::class.java) { call ->
            val uri = call.getArgument<TrustedManagedRef>(1).externalReference
            deleted += uri
            check(uri == card.document("song.mp3").toString())
            assertEquals(content, card.file("song.mp3").readText())
            check(card.file("song.mp3").delete())
            StorageMutationResult.Deleted
        }

        val error = runCatching {
            promotion(backend, deletion, receipt, verifier).copyPendingTreeAudioWithoutReplacing(
                context, ManagedDownloadRootHandle.TreeRoot(parent), pending, "song.tmp", "song.mp3",
                expectedSizeBytes = card.file("song.tmp").length(), fallbackLastModifiedMs = 0L
            )
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertEquals(listOf(card.document("song.mp3").toString()), deleted)
        assertFalse(card.file("song.mp3").exists())
        assertEquals("music", card.file("song.tmp").readText())
    }

    @Test
    fun `cancelling publication interrupts the pending audio read before creating a target`() = runBlocking {
        lateinit var publication: Job
        var readCancelled = false
        val backend = object : StorageBackend by SafStorageBackend(context) {
            override suspend fun <T> read(
                reference: StorageReference,
                block: suspend (InputStream) -> T
            ): StorageLookupResult<T> {
                assertEquals(StorageReference.SafRef(pending.uri), reference)
                publication.cancel()
                try {
                    yield()
                } catch (cancelled: CancellationException) {
                    readCancelled = true
                    throw cancelled
                }
                error("Read continued after publication was cancelled")
            }
        }

        publication = launch(start = CoroutineStart.LAZY) {
            promotion(backend).copyPendingTreeAudioWithoutReplacing(
                context, ManagedDownloadRootHandle.TreeRoot(parent), pending, "song.tmp", "song.mp3", 5L, 0L
            )
        }
        publication.join()

        assertTrue(readCancelled)
        assertFalse(card.file("song.mp3").exists())
        assertEquals("music", card.file("song.tmp").readText())
    }

    @Test
    fun `renaming pending audio returns the readable replacement document`() {
        card.renameWorks = true
        val result = promotion(SafStorageBackend(context)).renameTreeDocumentWithoutReplacing(
            context, parent, pending, "song.mp3"
        )

        val uri = requireNotNull(result).uri
        assertEquals(card.document("song.mp3"), uri)
        assertFalse(card.file("song.tmp").exists())
        assertEquals("music", requireNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { it.readText() })
    }
}
