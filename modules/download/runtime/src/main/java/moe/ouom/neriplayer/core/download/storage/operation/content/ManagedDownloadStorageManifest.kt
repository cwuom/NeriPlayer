package moe.ouom.neriplayer.core.download.storage.operation.content

import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import android.content.Context
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutationLocks
import moe.ouom.neriplayer.core.download.storage.FAST_INDEX_MANIFEST_LOCK_SHARD
import moe.ouom.neriplayer.core.download.storage.MANAGED_LIBRARY_MANIFEST_FILE_NAME
import moe.ouom.neriplayer.core.download.storage.TREE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import org.json.JSONObject

internal class ManagedDownloadStorageManifest(
    private val fastIndexManifestLocks: ManagedLibraryFastIndexMutationLocks,
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry,
    private val commitWriter: ManagedDownloadStorageCommitWriter,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess
) {
    internal suspend fun ensureManagedLibraryManifest(context: Context): String =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val root = directoryAccess.resolveRootBlocking(appContext)
            ensureManagedLibraryManifestForRoot(appContext, root)
        }

    internal fun ensureManagedLibraryManifestBlocking(
        context: Context,
        root: RootHandle
    ): String {
        readManagedLibraryIdBlocking(context, root)?.let { existing ->
            return existing
        }
        val libraryId = UUID.randomUUID().toString()
        val payload = JSONObject().apply {
            put("schemaVersion", 1)
            put("libraryId", libraryId)
            put("layoutVersion", 1)
            put("createdAtMs", System.currentTimeMillis())
            put("indexFormatVersion", 1)
        }.toString()
        val written = commitWriter.writeRootText(
            context = context,
            root = root,
            displayName = MANAGED_LIBRARY_MANIFEST_FILE_NAME,
            content = payload
        )
        if (written == null) {
            throw IOException("无法写入 Managed SAF root manifest")
        }
        return libraryId
    }

    internal fun readManagedLibraryIdBlocking(
        context: Context,
        root: RootHandle
    ): String? {
        return findManagedLibraryManifestEntry(
            context = context,
            root = root
        )
            ?.let { entry -> readTextInternal(context, entry.reference) }
            ?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
            ?.optString("libraryId")
            ?.takeIf(String::isNotBlank)
    }

    internal fun findManagedLibraryManifestEntry(
        context: Context,
        root: RootHandle
    ): StoredEntry? {
        return when (root) {
            is RootHandle.FileRoot -> {
                File(root.dir, MANAGED_LIBRARY_MANIFEST_FILE_NAME)
                    .takeIf { it.isFile }
                    ?.toStoredEntry()
            }

            is RootHandle.TreeRoot -> {
                treeChildRegistry.cachedTreeChild(
                    context = context,
                    parent = root.tree,
                    childName = MANAGED_LIBRARY_MANIFEST_FILE_NAME,
                    // manifest 是应用自己的稳定文件, 在写入窗口内无需重复查询根目录
                    maxCacheAgeMs = TREE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS
                )?.toStoredEntry()
            }
        }
    }

    internal suspend fun ensureManagedLibraryManifestForRoot(
        context: Context,
        root: RootHandle,
        rootIdentity: String = fastIndexRootIdentity(root)
    ): String {
        return fastIndexManifestLocks.withLock(
            rootIdentity = rootIdentity,
            shard = FAST_INDEX_MANIFEST_LOCK_SHARD
        ) {
            ensureManagedLibraryManifestBlocking(context, root)
        }
    }

    internal suspend fun readManagedLibraryIdForRoot(
        context: Context,
        root: RootHandle,
        rootIdentity: String = fastIndexRootIdentity(root)
    ): String? {
        return fastIndexManifestLocks.withLock(
            rootIdentity = rootIdentity,
            shard = FAST_INDEX_MANIFEST_LOCK_SHARD
        ) {
            readManagedLibraryIdBlocking(context, root)
        }
    }
}
