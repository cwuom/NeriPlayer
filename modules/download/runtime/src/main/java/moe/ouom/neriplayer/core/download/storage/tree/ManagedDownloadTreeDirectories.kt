package moe.ouom.neriplayer.core.download.storage.tree

import android.content.Context
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.core.download.storage.backend.SafDocumentRename
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.NO_MEDIA_FILE_NAME
import moe.ouom.neriplayer.core.download.storage.TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.core.download.storage.backend.TrustedManagedRef
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import moe.ouom.neriplayer.core.download.storage.tree.cache.QueriedTreeChild
import moe.ouom.neriplayer.core.download.storage.tree.query.ManagedDownloadTreeChildQuery
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.StoredEntry

internal class ManagedDownloadTreeDirectories(
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry,
    private val tag: String,
    private val deleteTrustedReference: (
        Context,
        TrustedManagedRef
    ) -> StorageMutationResult
) {
    private val subdirectoryCache = ConcurrentHashMap<String, DocumentFile>()
    private val ensuredNoMediaMarkers = ConcurrentHashMap<String, Boolean>()

    fun findOrCreateDirectory(context: Context, parent: DocumentFile, displayName: String): DocumentFile? {
        val cacheKey = "${ManagedDownloadTreeMutationLocks.keyFor(parent.uri)}|$displayName"
        subdirectoryCache[cacheKey]
            ?.takeIf { it.isDirectory }
            ?.let { return it }
        return ManagedDownloadTreeMutationLocks.withLock(parent.uri) {
            subdirectoryCache[cacheKey]
                ?.takeIf { it.isDirectory }
                ?.let { return@withLock it }
            findKnownManagedSubdirectory(context, parent, displayName)
                ?.also { subdirectoryCache[cacheKey] = it }
                ?.let { return@withLock it }
            val refresh = treeChildRegistry.peekTreeChildren(parent)?.let { children ->
                ManagedDownloadTreeChildRegistry.TreeChildrenRefresh(
                    children = children.toList(),
                    isComplete = true
                )
            } ?: treeChildRegistry.treeChildrenForWrite(context, parent)
            val existingChild = findManagedSubdirectoryChild(refresh.children, displayName)
            if (existingChild != null) {
                return@withLock treeChildRegistry.toDocumentFile(context, parent, existingChild)
                    ?.also { directory -> subdirectoryCache[cacheKey] = directory }
            }
            if (
                !refresh.isComplete &&
                    !ManagedDownloadTreeNaming.canCreateWhenChildrenQueryIsIncomplete(parent.uri)
            ) {
                NPLogger.w(
                    tag,
                    "SAF 子目录枚举不完整，跳过创建 $displayName: parent=${parent.uri}"
                )
                return@withLock null
            }

            val createdDirectory = try {
                parent.createDirectory(displayName)
            } catch (error: SecurityException) {
                throw error
            } catch (error: Exception) {
                // DocumentsProvider 可能在目录已存在但枚举尚未刷新时拒绝重复创建
                NPLogger.w(
                    tag,
                    "SAF 创建目录失败，准备重新查找已有目录: name=$displayName, " +
                        "parent=${parent.uri}, error=${error.message}", error
                )
                subdirectoryCache.remove(cacheKey)
                null
            }
            val resolvedDirectory = createdDirectory?.let { created ->
                treeChildRegistry.toTreeDocumentFileOrEnumerated(
                    context = context,
                    parent = parent,
                    child = created
                ) ?: created
            } ?: run {
                val retry = treeChildRegistry.refreshTreeChildrenWithStatus(context, parent)
                findManagedSubdirectoryChild(retry.children, displayName)
                    ?.let { child -> treeChildRegistry.toDocumentFile(context, parent, child) }
            }
            if (resolvedDirectory == null) {
                return@withLock null
            }
            if (
                createdDirectory != null &&
                    !ManagedDownloadTreeNaming.isExactTreeStoredName(
                        resolvedDirectory.name,
                        displayName
                    )
            ) {
                val canonicalChild = treeChildRegistry.refreshTreeChildrenWithStatus(
                    context = context,
                    parent = parent
                ).children.firstOrNull { child ->
                    child.isDirectory &&
                        ManagedDownloadTreeNaming.isExactTreeStoredName(
                            child.name,
                            displayName
                        ) &&
                        child.documentUri != resolvedDirectory.uri
                }
                if (canonicalChild != null) {
                    deleteContentReference(context, createdDirectory.uri)
                    treeChildRegistry.toDocumentFile(context, parent, canonicalChild)
                        ?.also { canonicalDirectory ->
                            subdirectoryCache[cacheKey] = canonicalDirectory
                        }
                        ?.let { return@withLock it }
                }
                NPLogger.w(
                    tag,
                    "SAF 提供方返回了实际子目录名称: expected=$displayName, " +
                        "actual=${resolvedDirectory.name}"
                )
            }
            subdirectoryCache[cacheKey] = resolvedDirectory
            val createdName = ManagedDownloadTreeNaming.resolveTreeStoredName(
                resolvedDirectory.name,
                displayName
            )
            treeChildRegistry.updateRememberedTreeChild(
                parent = parent,
                childName = createdName,
                documentUri = resolvedDirectory.uri,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis(),
                isDirectory = true
            )
            resolvedDirectory
        }
    }

    private fun deleteContentReference(context: Context, uri: android.net.Uri): Boolean {
        return deleteTrustedReference(
            context,
            TrustedManagedRef(
                reference = StorageReference.SafRef(uri),
                externalReference = uri.toString()
            )
        ).isConfirmedDelete()
    }

    fun findSubdirectories(
        context: Context,
        root: ManagedDownloadRootHandle,
        desiredName: String,
        canonicalLast: Boolean = false
    ): List<ManagedDownloadRootHandle> {
        val comparator = if (canonicalLast) {
            compareBy<NamedDirectoryRoot>(
                { if (it.name == desiredName) 1 else 0 },
                { ManagedDownloadTreeNaming.managedSubdirectoryOrdinal(it.name, desiredName) },
                { it.name }
            )
        } else {
            compareBy<NamedDirectoryRoot>(
                { if (it.name == desiredName) 0 else 1 },
                { ManagedDownloadTreeNaming.managedSubdirectoryOrdinal(it.name, desiredName) },
                { it.name }
            )
        }
        return listDirectoryChildren(context, root)
            .filter { ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(it.name, desiredName) }
            .sortedWith(comparator)
            .map(NamedDirectoryRoot::root)
    }

    fun listChildren(
        context: Context,
        root: ManagedDownloadRootHandle
    ): List<StoredEntry> {
        return when (root) {
            is ManagedDownloadRootHandle.FileRoot -> {
                root.dir.listFiles()
                    ?.map(ManagedDownloadStoredEntryMapper::fromFile)
                    .orEmpty()
            }

            is ManagedDownloadRootHandle.TreeRoot -> {
                treeChildRegistry.cachedTreeChildren(
                    context = context,
                    parent = root.tree,
                    maxCacheAgeMs = TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
                ).map(ManagedDownloadStoredEntryMapper::fromTreeChild)
            }
        }
    }

    fun listSubdirectoryEntries(
        context: Context,
        root: ManagedDownloadRootHandle,
        subdirectory: String
    ): List<StoredEntry> {
        return findSubdirectories(context, root, subdirectory, canonicalLast = true)
            .flatMap { childRoot -> listChildren(context, childRoot) }
            .filterNot(StoredEntry::isDirectory)
    }

    /** 现场列出子目录里的文件，不与整库扫描合并，也不改动目录缓存；没列全时返回 null */
    fun listSubdirectoryReferencesNow(
        context: Context,
        root: ManagedDownloadRootHandle,
        subdirectory: String
    ): Set<String>? {
        if (root !is ManagedDownloadRootHandle.TreeRoot) {
            return refreshSubdirectoryEntries(context, root, subdirectory)
                .takeIf(SubdirectoryEntriesRefresh::isComplete)
                ?.entries?.mapTo(hashSetOf(), StoredEntry::reference)
        }
        val references = hashSetOf<String>()
        completeChildren(context, root.tree)
            ?.filter { it.isDirectory && ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(it.name, subdirectory) }
            ?.forEach { child ->
                val directory = treeChildRegistry.toDocumentFile(context, root.tree, child) ?: return null
                val files = completeChildren(context, directory) ?: return null
                files.filterNot(QueriedTreeChild::isDirectory)
                    .mapTo(references) { file -> ManagedDownloadStoredEntryMapper.fromTreeChild(file).reference }
            } ?: return null
        return references
    }

    private fun completeChildren(context: Context, directory: DocumentFile): List<QueriedTreeChild>? =
        ManagedDownloadTreeChildQuery.queryChildrenApart(context, directory)
            ?.takeIf(ManagedDownloadTreeChildQuery.QueryResult::isComplete)?.children

    data class SubdirectoryEntriesRefresh(
        val entries: List<StoredEntry>,
        val isComplete: Boolean
    )

    data class RootEntriesRefresh(
        val entries: List<StoredEntry>,
        val isComplete: Boolean
    )

    /**
     * 一次刷新返回根目录和两个托管侧载目录，避免调用方分别重新枚举根目录
     */
    data class DownloadLibraryEntriesRefresh(
        val rootEntries: List<StoredEntry>,
        val coverEntries: List<StoredEntry>,
        val lyricEntries: List<StoredEntry>,
        val rootEntriesComplete: Boolean,
        val sidecarEntriesComplete: Boolean,
        val rootEmptyConfirmationPending: Boolean = false
    )

    data class ManagedMigrationEntriesRefresh(
        val rootEntries: List<StoredEntry>,
        val coverEntries: List<StoredEntry>,
        val lyricEntries: List<StoredEntry>,
        val isComplete: Boolean
    )

    fun refreshDownloadLibraryEntries(
        context: Context,
        root: ManagedDownloadRootHandle
    ): DownloadLibraryEntriesRefresh {
        return when (root) {
            is ManagedDownloadRootHandle.FileRoot -> {
                val rootChildren = root.dir.listFiles()
                    ?: return DownloadLibraryEntriesRefresh(
                        rootEntries = emptyList(),
                        coverEntries = emptyList(),
                        lyricEntries = emptyList(),
                        rootEntriesComplete = false,
                        sidecarEntriesComplete = false
                    )
                val rootEntries = rootChildren.map(ManagedDownloadStoredEntryMapper::fromFile)
                var sidecarEntriesComplete = true
                fun entriesFor(subdirectory: String): List<StoredEntry> {
                    val directories = rootChildren
                        .asSequence()
                        .filter(File::isDirectory)
                        .filter { directory ->
                            ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(
                                directory.name,
                                subdirectory
                            )
                        }
                        .sortedWith(
                            compareBy<File>(
                                { if (it.name == subdirectory) 0 else 1 },
                                { ManagedDownloadTreeNaming.managedSubdirectoryOrdinal(it.name, subdirectory) },
                                { it.name }
                            )
                        )
                    return buildList {
                        directories.forEach { directory ->
                            val children = directory.listFiles()
                            if (children == null) {
                                sidecarEntriesComplete = false
                            } else {
                                children
                                    .asSequence()
                                    .filterNot(File::isDirectory)
                                    .map(ManagedDownloadStoredEntryMapper::fromFile)
                                    .forEach(::add)
                            }
                        }
                    }
                }
                DownloadLibraryEntriesRefresh(
                    rootEntries = rootEntries,
                    coverEntries = entriesFor(COVER_SUBDIRECTORY),
                    lyricEntries = entriesFor(LYRIC_SUBDIRECTORY),
                    rootEntriesComplete = true,
                    sidecarEntriesComplete = sidecarEntriesComplete
                )
            }

            is ManagedDownloadRootHandle.TreeRoot -> {
                val rootRefresh = treeChildRegistry.refreshTreeChildrenWithStatus(
                    context = context,
                    parent = root.tree
                )
                val rootEntries = rootRefresh.children
                    .map(ManagedDownloadStoredEntryMapper::fromTreeChild)
                if (rootRefresh.requiresEmptyConfirmation) {
                    // 完整空根目录尚待二次确认，不再查询旧缓存中可能已被删除的侧载目录
                    return DownloadLibraryEntriesRefresh(
                        rootEntries = rootEntries,
                        coverEntries = emptyList(),
                        lyricEntries = emptyList(),
                        rootEntriesComplete = false,
                        sidecarEntriesComplete = false,
                        rootEmptyConfirmationPending = true
                    )
                }
                var sidecarEntriesComplete = rootRefresh.isComplete
                fun entriesFor(subdirectory: String): List<StoredEntry> {
                    val directories = rootRefresh.children
                        .asSequence()
                        .filter(QueriedTreeChild::isDirectory)
                        .filter { child ->
                            ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(
                                child.name,
                                subdirectory
                            )
                        }
                        .sortedWith(
                            compareBy(
                                { if (it.name == subdirectory) 0 else 1 },
                                { ManagedDownloadTreeNaming.managedSubdirectoryOrdinal(it.name, subdirectory) },
                                { it.name }
                            )
                        )
                    return buildList {
                        directories.forEach { child ->
                            val directory = treeChildRegistry.toDocumentFile(
                                context = context,
                                parent = root.tree,
                                child = child
                            )
                            if (directory == null) {
                                sidecarEntriesComplete = false
                                return@forEach
                            }
                            val childRefresh = treeChildRegistry.refreshTreeChildrenWithStatus(
                                context = context,
                                parent = directory
                            )
                            sidecarEntriesComplete =
                                sidecarEntriesComplete && childRefresh.isComplete
                            childRefresh.children
                                .asSequence()
                                .filterNot(QueriedTreeChild::isDirectory)
                                .map(ManagedDownloadStoredEntryMapper::fromTreeChild)
                                .forEach(::add)
                        }
                    }
                }
                DownloadLibraryEntriesRefresh(
                    rootEntries = rootEntries,
                    coverEntries = entriesFor(COVER_SUBDIRECTORY),
                    lyricEntries = entriesFor(LYRIC_SUBDIRECTORY),
                    rootEntriesComplete = rootRefresh.isComplete,
                    sidecarEntriesComplete = sidecarEntriesComplete
                )
            }
        }
    }

    fun refreshRootEntries(
        context: Context,
        root: ManagedDownloadRootHandle
    ): RootEntriesRefresh {
        return when (root) {
            is ManagedDownloadRootHandle.FileRoot -> {
                val children = root.dir.listFiles()
                    ?: return RootEntriesRefresh(emptyList(), isComplete = false)
                RootEntriesRefresh(
                    entries = children.map(ManagedDownloadStoredEntryMapper::fromFile),
                    isComplete = true
                )
            }

            is ManagedDownloadRootHandle.TreeRoot -> {
                val refresh = treeChildRegistry.refreshTreeChildrenWithStatus(
                    context = context,
                    parent = root.tree
                )
                RootEntriesRefresh(
                    entries = refresh.children.map(ManagedDownloadStoredEntryMapper::fromTreeChild),
                    isComplete = refresh.isComplete
                )
            }
        }
    }

    /**
     * 返回已确认完整的根目录缓存，清理路径可先复用它来避免重复 Binder 枚举
     * 缓存过期或不存在时返回 null，由调用方执行一次完整刷新并保守处理失败
     */
    fun cachedRootEntries(
        root: ManagedDownloadRootHandle
    ): RootEntriesRefresh? {
        return when (root) {
            is ManagedDownloadRootHandle.FileRoot -> {
                val children = root.dir.listFiles() ?: return null
                RootEntriesRefresh(
                    entries = children.map(ManagedDownloadStoredEntryMapper::fromFile),
                    isComplete = true
                )
            }

            is ManagedDownloadRootHandle.TreeRoot -> {
                val children = treeChildRegistry.cachedTreeChildrenIfFresh(
                    parent = root.tree,
                    maxCacheAgeMs = TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
                )
                    ?: return null
                RootEntriesRefresh(
                    entries = children.map(ManagedDownloadStoredEntryMapper::fromTreeChild),
                    isComplete = true
                )
            }
        }
    }

    fun refreshManagedMigrationEntries(
        context: Context,
        root: ManagedDownloadRootHandle,
        requiresSidecarEntries: (List<StoredEntry>) -> Boolean = { true }
    ): ManagedMigrationEntriesRefresh {
        return when (root) {
            is ManagedDownloadRootHandle.FileRoot -> {
                val rootChildren = root.dir.listFiles()
                    ?: return ManagedMigrationEntriesRefresh(
                        rootEntries = emptyList(),
                        coverEntries = emptyList(),
                        lyricEntries = emptyList(),
                        isComplete = false
                    )
                val rootEntries = rootChildren.map(ManagedDownloadStoredEntryMapper::fromFile)
                if (!requiresSidecarEntries(rootEntries)) {
                    return ManagedMigrationEntriesRefresh(
                        rootEntries = rootEntries,
                        coverEntries = emptyList(),
                        lyricEntries = emptyList(),
                        isComplete = true
                    )
                }
                var isComplete = true
                fun entriesFor(subdirectory: String): List<StoredEntry> {
                    return buildList {
                        rootChildren
                            .asSequence()
                            .filter(File::isDirectory)
                            .filter { directory ->
                                ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(
                                    directory.name,
                                    subdirectory
                                )
                            }
                            .forEach { directory ->
                                val children = directory.listFiles()
                                if (children == null) {
                                    isComplete = false
                                } else {
                                    children
                                        .asSequence()
                                        .filterNot(File::isDirectory)
                                        .map(ManagedDownloadStoredEntryMapper::fromFile)
                                        .forEach(::add)
                                }
                            }
                    }
                }
                ManagedMigrationEntriesRefresh(
                    rootEntries = rootEntries,
                    coverEntries = entriesFor(COVER_SUBDIRECTORY),
                    lyricEntries = entriesFor(LYRIC_SUBDIRECTORY),
                    isComplete = isComplete
                )
            }

            is ManagedDownloadRootHandle.TreeRoot -> {
                val rootRefresh = treeChildRegistry.refreshTreeChildrenWithStatus(
                    context = context,
                    parent = root.tree
                )
                val rootEntries = rootRefresh.children
                    .map(ManagedDownloadStoredEntryMapper::fromTreeChild)
                if (!requiresSidecarEntries(rootEntries)) {
                    return ManagedMigrationEntriesRefresh(
                        rootEntries = rootEntries,
                        coverEntries = emptyList(),
                        lyricEntries = emptyList(),
                        isComplete = rootRefresh.isComplete
                    )
                }
                var isComplete = rootRefresh.isComplete
                fun entriesFor(subdirectory: String): List<StoredEntry> {
                    return buildList {
                        rootRefresh.children
                            .asSequence()
                            .filter(QueriedTreeChild::isDirectory)
                            .filter { child ->
                                ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(
                                    child.name,
                                    subdirectory
                                )
                            }
                            .forEach { child ->
                                val directory = treeChildRegistry.toDocumentFile(
                                    context,
                                    root.tree,
                                    child
                                )
                                if (directory == null) {
                                    isComplete = false
                                } else {
                                    val childRefresh = treeChildRegistry.refreshTreeChildrenWithStatus(
                                        context = context,
                                        parent = directory
                                    )
                                    isComplete = isComplete && childRefresh.isComplete
                                    childRefresh.children
                                        .asSequence()
                                        .filterNot(QueriedTreeChild::isDirectory)
                                        .map(ManagedDownloadStoredEntryMapper::fromTreeChild)
                                        .forEach(::add)
                                }
                            }
                    }
                }
                ManagedMigrationEntriesRefresh(
                    rootEntries = rootEntries,
                    coverEntries = entriesFor(COVER_SUBDIRECTORY),
                    lyricEntries = entriesFor(LYRIC_SUBDIRECTORY),
                    isComplete = isComplete
                )
            }
        }
    }

    fun refreshSubdirectoryEntries(
        context: Context,
        root: ManagedDownloadRootHandle,
        subdirectory: String
    ): SubdirectoryEntriesRefresh {
        return when (root) {
            is ManagedDownloadRootHandle.FileRoot -> {
                val directories = root.dir.listFiles()
                    ?.filter(File::isDirectory)
                    ?.filter { directory ->
                        ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(
                            directory.name,
                            subdirectory
                        )
                    }
                    ?.sortedWith(compareBy<File>(
                        { if (it.name == subdirectory) 0 else 1 },
                        { ManagedDownloadTreeNaming.managedSubdirectoryOrdinal(it.name, subdirectory) },
                        { it.name }
                    ))
                if (directories == null) {
                    SubdirectoryEntriesRefresh(emptyList(), isComplete = false)
                } else {
                    var isComplete = true
                    val entries = buildList {
                        directories.forEach { directory ->
                            val children = directory.listFiles()
                            if (children == null) {
                                isComplete = false
                                return@forEach
                            }
                            children
                                .filterNot(File::isDirectory)
                                .mapTo(this, ManagedDownloadStoredEntryMapper::fromFile)
                        }
                    }
                    SubdirectoryEntriesRefresh(entries, isComplete)
                }
            }

            is ManagedDownloadRootHandle.TreeRoot -> {
                val rootRefresh = treeChildRegistry.refreshTreeChildrenWithStatus(
                    context = context,
                    parent = root.tree
                )
                val directoryChildren = rootRefresh.children
                    .filter(QueriedTreeChild::isDirectory)
                    .filter { child ->
                        ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(
                            child.name,
                            subdirectory
                        )
                    }
                    .sortedWith(compareBy(
                        { if (it.name == subdirectory) 0 else 1 },
                        { ManagedDownloadTreeNaming.managedSubdirectoryOrdinal(it.name, subdirectory) },
                        { it.name }
                    ))
                var isComplete = rootRefresh.isComplete
                val entries = buildList {
                    directoryChildren.forEach { child ->
                        val directory = treeChildRegistry.toDocumentFile(context, root.tree, child)
                        if (directory == null) {
                            isComplete = false
                            return@forEach
                        }
                        val childRefresh = treeChildRegistry.refreshTreeChildrenWithStatus(
                            context = context,
                            parent = directory
                        )
                        isComplete = isComplete && childRefresh.isComplete
                        childRefresh.children
                            .filterNot(QueriedTreeChild::isDirectory)
                            .mapTo(this, ManagedDownloadStoredEntryMapper::fromTreeChild)
                    }
                }
                SubdirectoryEntriesRefresh(entries, isComplete)
            }
        }
    }

    fun ensureManagedMediaScanIsolation(subdirectory: String, directory: File) {
        runCatching {
            ManagedDownloadMediaScanIsolation.ensureFileDirectory(
                subdirectory = subdirectory,
                directory = directory,
                ensuredMarkers = ensuredNoMediaMarkers
            )
        }.onFailure {
            NPLogger.w(
                tag,
                "创建 $subdirectory 目录 .nomedia 失败，继续写入侧载文件: " +
                    "${it.javaClass.simpleName}: ${it.message}",
                it
            )
        }
    }

    fun ensureManagedMediaScanIsolation(
        context: Context,
        subdirectory: String,
        directory: DocumentFile
    ) {
        try {
            ManagedDownloadMediaScanIsolation.ensureTreeDirectory(
                context = context,
                subdirectory = subdirectory,
                directory = directory,
                ensuredMarkers = ensuredNoMediaMarkers,
                hasCachedChild = { lookupContext, parent, childName ->
                    hasExistingNoMediaMarker(lookupContext, parent, childName)
                },
                createMarker = { parent ->
                    createNoMediaMarker(context, parent)
                },
                isMarkerAccessible = { lookupContext, marker ->
                    ManagedDownloadReferenceIo.inspect(
                        lookupContext,
                        marker.uri.toString()
                    )
                },
                rememberMarker = { marker, storedName ->
                    treeChildRegistry.updateRememberedTreeChild(
                        parent = directory,
                        childName = storedName,
                        documentUri = marker.uri,
                        sizeBytes = 0L,
                        lastModifiedMs = System.currentTimeMillis(),
                        isDirectory = false
                    )
                    cleanupEmptyNumberedNoMediaMarkers(context, directory)
                }
            )
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(
                tag,
                "创建 $subdirectory 目录 .nomedia 失败，继续写入侧载文件: " +
                    "${error.javaClass.simpleName}: ${error.message}",
                error
            )
        }
    }

    fun clear() {
        subdirectoryCache.clear()
        ensuredNoMediaMarkers.clear()
    }

    fun forgetDeletedReferences(deletedReferences: Set<String>) {
        if (deletedReferences.isEmpty()) return
        subdirectoryCache.forEach { (cacheKey, directory) ->
            if (directory.uri.toString() in deletedReferences) {
                subdirectoryCache.remove(cacheKey, directory)
            }
        }
        deletedReferences
            .filterNot { reference -> reference.startsWith("/") }
            .forEach(ensuredNoMediaMarkers::remove)
    }

    private fun findManagedSubdirectoryChild(
        children: Collection<QueriedTreeChild>,
        displayName: String
    ): QueriedTreeChild? {
        return children
            .filter(QueriedTreeChild::isDirectory)
            .filter { child -> ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(child.name, displayName) }
            .sortedWith(
                compareBy(
                    { if (it.name == displayName) 0 else 1 },
                    { ManagedDownloadTreeNaming.managedSubdirectoryOrdinal(it.name, displayName) },
                    QueriedTreeChild::name
                )
            )
            .firstOrNull()
    }

    private fun findKnownManagedSubdirectory(
        context: Context,
        parent: DocumentFile,
        displayName: String
    ): DocumentFile? {
        treeChildRegistry.peekTreeChild(parent, displayName)
            ?.takeIf(QueriedTreeChild::isDirectory)
            ?.let { child ->
                treeChildRegistry.toDocumentFile(context, parent, child)
            }
            ?.let { return it }
        val child = findManagedSubdirectoryChild(
            children = treeChildRegistry.peekTreeChildren(parent).orEmpty(),
            displayName = displayName
        ) ?: return null
        return treeChildRegistry.toDocumentFile(context, parent, child)
    }

    private fun hasExistingNoMediaMarker(
        context: Context,
        directory: DocumentFile,
        childName: String
    ): Boolean {
        if (childName != NO_MEDIA_FILE_NAME) return false
        val shouldCleanupNumberedMarkers =
            ensuredNoMediaMarkers[directory.uri.toString()] != true
        val cached = treeChildRegistry.cachedTreeChild(context, directory, childName)
        if (cached != null) {
            treeChildRegistry.toDocumentFile(context, directory, cached)
                ?.takeIf { isAccessibleMarker(context, it) }
                ?.let {
                    if (shouldCleanupNumberedMarkers) {
                        cleanupEmptyNumberedNoMediaMarkers(context, directory)
                    }
                    return true
                }
        }
        val refresh = treeChildRegistry.refreshTreeChildrenWithStatus(context, directory)
        if (!refresh.isComplete) {
            throw IOException("无法确认 .nomedia 是否存在: ${directory.uri}")
        }
        val refreshed = refresh.children.firstOrNull { child ->
            child.name == childName && !child.isDirectory
        }
        val marker = refreshed?.let { child ->
            treeChildRegistry.toDocumentFile(context, directory, child)
        }
        if (marker == null || !isAccessibleMarker(context, marker)) return false
        if (shouldCleanupNumberedMarkers) {
            cleanupEmptyNumberedNoMediaMarkers(context, directory)
        }
        return true
    }

    private fun cleanupEmptyNumberedNoMediaMarkers(context: Context, directory: DocumentFile) {
        val refresh = treeChildRegistry.refreshTreeChildrenWithStatus(context, directory)
        if (!refresh.isComplete) throw IOException("无法完整读取 .nomedia 标记目录: ${directory.uri}")
        val numberedMarker = Regex("^ ?\\([1-9][0-9]*\\)\\.nomedia$")
        refresh.children.filter { child ->
            !child.isDirectory && child.sizeBytes == 0L && numberedMarker.matches(child.name)
        }.forEach { child ->
            val marker = markerDocument(context, directory, child.documentUri)
            // 只收敛空的编号标记，名称相似但有内容的文件和目录必须保留
            if (marker.name != child.name || !marker.isFile || marker.length() != 0L) return@forEach
            val empty = context.contentResolver.openInputStream(marker.uri)?.use { it.read() == -1 }
            if (empty == true) {
                discardCreatedMarker(context, marker)
                treeChildRegistry.forgetTreeChildName(directory, child.name)
            }
        }
    }

    private fun createNoMediaMarker(context: Context, parent: DocumentFile): DocumentFile? {
        val mimeTypes = listOf("application/octet-stream", "text/plain")
        mimeTypes.forEach { mimeType ->
            // 创建失败也可能已经留下文件，换名称重试前必须重新确认
            if (hasExistingNoMediaMarker(context, parent, NO_MEDIA_FILE_NAME)) return null
            createNoMediaMarkerWithName(
                context = context,
                parent = parent,
                mimeType = mimeType,
                requestedName = NO_MEDIA_FILE_NAME
            )?.let { return it }
        }
        val temporaryName = NO_MEDIA_FILE_NAME.removePrefix(".")
        mimeTypes.forEach { mimeType ->
            if (hasExistingNoMediaMarker(context, parent, NO_MEDIA_FILE_NAME)) return null
            createNoMediaMarkerWithName(
                context = context,
                parent = parent,
                mimeType = mimeType,
                requestedName = temporaryName
            )?.let { marker ->
                val renamedUri = try {
                    SafDocumentRename.rename(
                        context.contentResolver,
                        marker.uri,
                        NO_MEDIA_FILE_NAME
                    )
                } catch (error: SecurityException) {
                    throw error
                } catch (error: Exception) {
                    NPLogger.fallback(tag, "重命名为 .nomedia 失败: parent=${parent.uri}", error)
                    null
                }
                if (renamedUri != null) {
                    val renamedMarker = markerDocument(context, parent, renamedUri)
                    val storedName = ManagedDownloadTreeNaming.resolveTreeStoredName(
                        renamedMarker.name,
                        NO_MEDIA_FILE_NAME
                    )
                    if (storedName == NO_MEDIA_FILE_NAME && isAccessibleMarker(context, renamedMarker)) {
                        return renamedMarker
                    }
                    // 改名后旧 URI 可能已经失效，只回收本次创建文件的最新引用
                    discardCreatedMarker(context, renamedMarker)
                } else {
                    discardCreatedMarker(context, marker)
                }
            }
        }
        return null
    }

    private fun createNoMediaMarkerWithName(
        context: Context,
        parent: DocumentFile,
        mimeType: String,
        requestedName: String
    ): DocumentFile? {
        val createdUri = try {
            DocumentsContract.createDocument(
                context.contentResolver,
                parent.uri,
                mimeType,
                requestedName
            )
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            NPLogger.fallback(tag, "创建 .nomedia 失败: parent=${parent.uri}, name=$requestedName, mime=$mimeType", error)
            null
        } ?: return null
        val marker = markerDocument(context, parent, createdUri)
        val storedName = ManagedDownloadTreeNaming.resolveTreeStoredName(
            marker.name,
            requestedName
        )
        if (storedName != requestedName) {
            discardCreatedMarker(context, marker)
            return null
        }
        if (!materializeNoMediaMarker(context, marker)) {
            discardCreatedMarker(context, marker)
            return null
        }
        return marker.takeIf { isAccessibleMarker(context, it) }
            ?: run {
                discardCreatedMarker(context, marker)
                null
            }
    }

    private fun discardCreatedMarker(context: Context, marker: DocumentFile) {
        if (!deleteDocument(context, marker)) {
            throw IOException("无法确认本次创建的 .nomedia 候选已回收: ${marker.uri}")
        }
    }

    private fun markerDocument(
        context: Context,
        parent: DocumentFile,
        documentUri: android.net.Uri
    ): DocumentFile {
        val scopedUri = DocumentsContract.buildDocumentUriUsingTree(
            parent.uri,
            DocumentsContract.getDocumentId(documentUri)
        )
        return requireNotNull(DocumentFile.fromSingleUri(context, scopedUri))
    }

    private fun materializeNoMediaMarker(context: Context, marker: DocumentFile): Boolean {
        return try {
            context.contentResolver.openOutputStream(marker.uri, "w")?.use { } != null
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            NPLogger.fallback(tag, "写入 .nomedia 失败: ${marker.uri}", error)
            false
        }
    }

    private fun isAccessibleMarker(context: Context, marker: DocumentFile): Boolean {
        val accessResult = ManagedDownloadReferenceIo.inspect(context, marker.uri.toString())
        return when (accessResult) {
            ManagedDownloadReferenceIo.AccessResult.Accessible -> true
            ManagedDownloadReferenceIo.AccessResult.PermissionLost -> {
                throw SecurityException("SAF marker permission lost: ${marker.uri}")
            }
            ManagedDownloadReferenceIo.AccessResult.Missing -> false
            is ManagedDownloadReferenceIo.AccessResult.ProviderFailure -> throw accessResult.error
        }
    }

    private fun deleteDocument(context: Context, document: DocumentFile): Boolean {
        return deleteContentReference(context, document.uri)
    }

    private fun listDirectoryChildren(
        context: Context,
        root: ManagedDownloadRootHandle
    ): List<NamedDirectoryRoot> {
        return when (root) {
            is ManagedDownloadRootHandle.FileRoot -> root.dir.listFiles()
                ?.filter(File::isDirectory)
                ?.map { file ->
                    NamedDirectoryRoot(
                        name = file.name,
                        root = ManagedDownloadRootHandle.FileRoot(file)
                    )
                }
                .orEmpty()

            is ManagedDownloadRootHandle.TreeRoot -> {
                treeChildRegistry.cachedTreeChildren(
                    context = context,
                    parent = root.tree,
                    maxCacheAgeMs = TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
                )
                    .filter(QueriedTreeChild::isDirectory)
                    .mapNotNull { child ->
                        treeChildRegistry.toDocumentFile(context, root.tree, child)?.let { file ->
                            NamedDirectoryRoot(
                                name = child.name,
                                root = ManagedDownloadRootHandle.TreeRoot(file)
                            )
                        }
                    }
            }
        }
    }

    private data class NamedDirectoryRoot(
        val name: String,
        val root: ManagedDownloadRootHandle
    )
}

private fun StorageMutationResult.isConfirmedDelete(): Boolean {
    return this is StorageMutationResult.Deleted || this is StorageMutationResult.Missing
}
