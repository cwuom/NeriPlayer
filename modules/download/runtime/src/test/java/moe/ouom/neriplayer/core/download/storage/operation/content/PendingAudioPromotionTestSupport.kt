package moe.ouom.neriplayer.core.download.storage.operation.content

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.sync.Mutex
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.createManagedReferenceDeleteExecutor
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStorageAudioFinalization
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadMetadataCodec
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTerminalCleanup
import org.json.JSONObject
import org.mockito.Mockito.mock

internal class PendingAudioPromotionTestSupport(base: File) {
    val context: Context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
        override fun getExternalFilesDir(type: String?): File = base
    }
    private val storage = ManagedDownloadStorage
    private val registry = storage.treeChildRegistryForTest()
    private val directories = storage.treeDirectoriesForTest()
    private val access = storage.directoryAccessForTest()
    private val temporaryRoot = ManagedDownloadStorageTemporaryRoot(registry, directories)
    private val snapshots = mock(ManagedDownloadStorageSnapshotPublication::class.java)
    private val deletion = ManagedDownloadStorageDeletion(
        Mutex(), createManagedReferenceDeleteExecutor(), registry, directories, access, snapshots
    )
    val root = storage.rootResolverForTest().createDefaultRoot(context)
    val audioFile = File(root.dir, "Song.flac.npdl_pending.op-1.pending").apply { writeText("audio") }
    val audio = audioFile.toStoredEntry()
    val pendingFile = File(root.dir, "Song.flac.npmeta.pending.json").apply { writeText(payload("Song.flac")) }
    val pending = pendingFile.toStoredEntry()
    val stagedFile = File(root.dir, "Song (2).flac.npmeta.json")

    fun payload(name: String) = JSONObject()
        .put("stableKey", "song")
        .put("operationId", "op-1")
        .put("downloadFinalized", true)
        .put("audioFileName", name)
        .put("name", "Current title")
        .toString()

    fun core(writer: ManagedDownloadStorageCommitWriter = ManagedDownloadStorageCommitWriter(
        registry, directories, "PendingAudioPromotion"
    )) = ManagedDownloadStorageCoreMetadata(
        storage.snapshotCacheStoreForTest(), registry, directories, writer, deletion, access,
        storage.metadataForTest(), storage.publicationReceiptForTest(), snapshots, temporaryRoot,
        ManagedDownloadMetadataCodec
    )

    fun finalization(promotion: ManagedDownloadStorageAudioPromotion) = ManagedDownloadStorageAudioFinalization(
        promotion, core(), access, storage.metadataForTest(), storage.publicationReceiptForTest(),
        snapshots, temporaryRoot, mock(ManagedDownloadStorageTerminalCleanup::class.java),
        storage.treeAudioPromotionForTest()
    )

    fun stage(core: ManagedDownloadStorageCoreMetadata): Boolean {
        val raw = pendingFile.readText()
        return core.promotePendingCoreMetadata(
            context, root, audio, pending, raw,
            requireNotNull(ManagedDownloadMetadataCodec.parseDownloadedAudioMetadataJson(raw)), "Song (2).flac"
        )
    }
}
