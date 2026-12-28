package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.TemporaryDirectoryEntries
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_TEMPORARY_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.core.download.storage.tree.cache.QueriedTreeChild

internal class ManagedDownloadStorageTemporaryRoot(
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry,
    private val treeDirectories: ManagedDownloadTreeDirectories
) {
    internal fun resolveTemporaryRoot(
        context: Context,
        root: RootHandle,
        create: Boolean
    ): RootHandle? {
        return when (root) {
            is RootHandle.FileRoot -> {
                val directory = File(root.dir, DOWNLOAD_TEMPORARY_DIR_NAME)
                if (!create && !directory.isDirectory) {
                    null
                } else {
                    if (directory.exists() && !directory.isDirectory) {
                        throw IOException("下载临时路径不是目录: ${directory.absolutePath}")
                    }
                    if (create && !directory.isDirectory &&
                        !directory.mkdirs() && !directory.isDirectory
                    ) {
                        throw IOException("无法创建下载临时目录: ${directory.absolutePath}")
                    }
                    if (directory.isDirectory) {
                        treeDirectories.ensureManagedMediaScanIsolation(
                            DOWNLOAD_TEMPORARY_DIR_NAME,
                            directory
                        )
                        RootHandle.FileRoot(directory)
                    } else {
                        null
                    }
                }
            }

            is RootHandle.TreeRoot -> {
                val directory = if (create) {
                    treeDirectories.findOrCreateDirectory(
                        context = context,
                        parent = root.tree,
                        displayName = DOWNLOAD_TEMPORARY_DIR_NAME
                    )
                } else {
                    findExistingTemporaryTreeDirectory(
                        context = context,
                        root = root,
                        forceRefresh = false
                    ).first
                }
                directory?.also {
                    treeDirectories.ensureManagedMediaScanIsolation(
                        context = context,
                        subdirectory = DOWNLOAD_TEMPORARY_DIR_NAME,
                        directory = it
                    )
                }?.let(RootHandle::TreeRoot)
            }
        }
    }

    internal fun findExistingTemporaryTreeDirectory(
        context: Context,
        root: RootHandle.TreeRoot,
        forceRefresh: Boolean
    ): Pair<DocumentFile?, Boolean> {
        val refresh = if (forceRefresh) {
            treeChildRegistry.refreshTreeChildrenWithStatus(context, root.tree)
        } else {
            val cached = treeChildRegistry.cachedTreeChildrenIfFresh(
                parent = root.tree,
                maxCacheAgeMs = TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
            )
            cached?.let {
                ManagedDownloadTreeChildRegistry.TreeChildrenRefresh(
                    children = it.toList(),
                    isComplete = true
                )
            } ?: treeChildRegistry.refreshTreeChildrenWithStatus(context, root.tree)
        }
        val child = refresh.children
            .asSequence()
            .filter(QueriedTreeChild::isDirectory)
            .filter { candidate ->
                ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(
                    candidate.name,
                    DOWNLOAD_TEMPORARY_DIR_NAME
                )
            }
            .sortedWith(
                compareBy(
                    { if (it.name == DOWNLOAD_TEMPORARY_DIR_NAME) 0 else 1 },
                    { it.name }
                )
            )
            .firstOrNull()
        val directory = child?.let {
            treeChildRegistry.toDocumentFile(context, root.tree, it)
        }
        return directory to (refresh.isComplete && (child == null || directory != null))
    }

    internal fun readPendingRecoveryEntries(
        context: Context,
        root: RootHandle,
        forceRefresh: Boolean,
        migrationSource: Boolean
    ): TemporaryDirectoryEntries {
        // 迁移已在目录租约内单独清理 .tmp，剩余内容不能再按宽松的旧版规则认领
        if (migrationSource) return TemporaryDirectoryEntries(emptyList(), isComplete = true, exists = false)
        return readTemporaryDirectoryEntries(context, root, forceRefresh, rootAlreadyRefreshed = true)
    }

    internal fun readTemporaryDirectoryEntries(
        context: Context,
        root: RootHandle,
        forceRefresh: Boolean,
        rootAlreadyRefreshed: Boolean = false
    ): TemporaryDirectoryEntries {
        return when (root) {
            is RootHandle.FileRoot -> {
                val directory = File(root.dir, DOWNLOAD_TEMPORARY_DIR_NAME)
                if (!directory.exists()) {
                    TemporaryDirectoryEntries(emptyList(), isComplete = true, exists = false)
                } else if (!directory.isDirectory) {
                    TemporaryDirectoryEntries(emptyList(), isComplete = false, exists = true)
                } else {
                    val children = directory.listFiles()
                    if (children == null) {
                        TemporaryDirectoryEntries(emptyList(), isComplete = false, exists = true)
                    } else {
                        TemporaryDirectoryEntries(
                            entries = children.map(ManagedDownloadStoredEntryMapper::fromFile),
                            isComplete = true,
                            exists = true
                        )
                    }
                }
            }

            is RootHandle.TreeRoot -> {
                val (directory, rootComplete) = findExistingTemporaryTreeDirectory(
                    context = context,
                    root = root,
                    // 调用方刚完成根目录列举，要求刷新时只重新读取 .tmp 子目录
                    forceRefresh = forceRefresh && !rootAlreadyRefreshed
                )
                if (directory == null) {
                    TemporaryDirectoryEntries(
                        entries = emptyList(),
                        isComplete = rootComplete,
                        exists = false
                    )
                } else {
                    val childRefresh = if (forceRefresh) {
                        treeChildRegistry.refreshTreeChildrenWithStatus(context, directory)
                    } else {
                        val cached = treeChildRegistry.cachedTreeChildrenIfFresh(
                            parent = directory,
                            maxCacheAgeMs = TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
                        )
                        cached?.let {
                            ManagedDownloadTreeChildRegistry.TreeChildrenRefresh(
                                children = it.toList(),
                                isComplete = true
                            )
                        } ?: treeChildRegistry.refreshTreeChildrenWithStatus(context, directory)
                    }
                    TemporaryDirectoryEntries(
                        entries = childRefresh.children
                            .map(ManagedDownloadStoredEntryMapper::fromTreeChild),
                        isComplete = rootComplete && childRefresh.isComplete,
                        exists = true
                    )
                }
            }
        }
    }
}
