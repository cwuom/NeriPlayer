package moe.ouom.neriplayer.core.download.storage.operation.content

import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadMetadataCodec
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.recovery.*

internal class ManagedDownloadStorageMetadataWrites(
    private val commitWriter: ManagedDownloadStorageCommitWriter,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val publicationReceipt: ManagedDownloadStoragePublicationReceipt,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication,
    private val metadataCodec: ManagedDownloadMetadataCodec,
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore
) {
    internal suspend fun saveMetadata(context: Context, audio: StoredEntry, json: String): Boolean = withContext(Dispatchers.IO) {
        saveMetadataBlocking(context, audio, json)
    }

    internal suspend fun prepareLegacyMetadataUpgrade(context: Context) = withContext(Dispatchers.IO) {
        snapshotPublication.invalidateSnapshotCache(context.applicationContext)
    }

    internal suspend fun saveMetadataForLegacyUpgrade(
        context: Context,
        audio: StoredEntry,
        json: String,
        expectedAbsent: Boolean,
        knownMetadataEntry: StoredEntry? = null
    ): Boolean = saveMetadataForLegacyUpgradeImpl(context, audio, json, expectedAbsent, knownMetadataEntry)

    internal suspend fun saveMetadataForLegacyUpgradeImpl(
        context: Context,
        audio: StoredEntry,
        json: String,
        expectedAbsent: Boolean,
        knownMetadataEntry: StoredEntry? = null
    ): Boolean = withContext(Dispatchers.IO) {
        saveMetadataBlocking(
            context = context,
            audio = audio,
            json = json,
            updateSnapshotCache = false,
            expectedAbsent = expectedAbsent,
            knownMetadataEntry = knownMetadataEntry
        )
    }

    internal fun saveMetadataBlocking(
        context: Context,
        audio: StoredEntry,
        json: String,
        updateSnapshotCache: Boolean = true,
        expectedAbsent: Boolean = false,
        knownMetadataEntry: StoredEntry? = null
    ): Boolean {
        val metadata = metadataCodec.parseDownloadedAudioMetadataJson(json)
        if (metadata == null) {
            snapshotPublication.invalidateSnapshotCache(context)
            return false
        }
        val root = directoryAccess.resolveRootBlocking(context)
        val content = preserveAudioPublicationReceipt(
            publicationReceipt.readAudioPublicationMetadata(
                context, root, audio.logicalName,
                // 升级中的只创建写入不会覆盖已有文件，其余保存必须确认正式凭据未被缓存漏掉
                refreshFormalMetadataIfMissing = !expectedAbsent
            )?.toString(), json
        )
        val expectedMetadata = if (content == json) metadata else metadataCodec.parseDownloadedAudioMetadataJson(content)
        if (expectedMetadata == null) {
            snapshotPublication.invalidateSnapshotCache(context)
            return false
        }
        val metadataEntry = commitWriter.writeRootText(
            context = context,
            root = root,
            displayName = "${audio.logicalName}$METADATA_SUFFIX",
            content = content,
            expectedAbsent = expectedAbsent,
            knownTargetEntry = knownMetadataEntry
        )
        if (metadataEntry == null) {
            snapshotPublication.invalidateSnapshotCache(context)
            return false
        }
        val storedContent = readTextInternal(context, metadataEntry.reference)
        val storedMetadata = storedContent?.let(metadataCodec::parseDownloadedAudioMetadataJson)
        if (storedMetadata == null || !isMetadataWriteVerified(expected = expectedMetadata, actual = storedMetadata) ||
            content != json && storedContent != content
        ) {
            snapshotPublication.invalidateSnapshotCache(context)
            NPLogger.w(TAG, "下载元数据写入读回校验失败: ${audio.name}")
            return false
        }
        if (
            updateSnapshotCache &&
            !snapshotCacheStore.updateAfterMetadataWrite(context, metadataEntry, storedMetadata)
        ) {
            snapshotPublication.invalidateSnapshotCache(context)
        }
        return true
    }
}
