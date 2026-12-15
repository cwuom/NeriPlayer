package moe.ouom.neriplayer.core.download.storage.tree

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.core.download.pendingAudioWriteNames
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_TEMPORARY_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.file.cache.ManagedDownloadFileChildNameCache
import moe.ouom.neriplayer.core.download.storage.naming.ManagedDownloadStorageNaming
import moe.ouom.neriplayer.core.download.storage.tree.cache.ManagedDownloadTreeChildCache
import moe.ouom.neriplayer.core.download.storage.tree.cache.QueriedTreeChild
import moe.ouom.neriplayer.core.download.storage.tree.cache.TreeChildNameRefreshMerger
import moe.ouom.neriplayer.core.download.storage.tree.query.ManagedDownloadTreeChildQuery
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.TreeChildNameRefresh

internal class ManagedDownloadTreeChildRegistry(
    writeCacheValidateIntervalMs: Long,
    private val treeCacheValidateIntervalMs: Long,
    private val treeWriteCacheValidateIntervalMs: Long,
    private val onTreeQueryFailed: (Throwable) -> Unit
) {
    private val treeChildCache = ManagedDownloadTreeChildCache()
    private val fileChildNameCache = ManagedDownloadFileChildNameCache(
        writeCacheValidateIntervalMs = writeCacheValidateIntervalMs
    )
    private val childNameReservationLocks = Array(ManagedDownloadTreeChildCache.MAX_CACHED_PARENT_COUNT) { Any() }
    private val consecutiveEmptyRefreshes = ConcurrentHashMap<String, Int>()

    fun queryTreeChildren(context: Context, parent: DocumentFile): List<QueriedTreeChild> {
        return ManagedDownloadTreeChildQuery.queryChildren(context, parent, onTreeQueryFailed)
    }

    fun rememberFileChildName(dir: File, childName: String, pendingFile: File? = null) {
        fileChildNameCache.rememberName(dir, childName, pendingFile)
    }

    fun reserveUniqueFileChildName(dir: File, desiredName: String): String {
        return fileChildNameCache.reserveUniqueName(dir, desiredName)
    }

    fun forgetFileChildName(dir: File, childName: String) {
        fileChildNameCache.forgetName(dir, childName)
    }

    fun cachedTreeChildrenNames(context: Context, parent: DocumentFile): Set<String> {
        return cachedTreeChildrenNames(
            context = context,
            parent = parent,
            maxCacheAgeMs = treeCacheValidateIntervalMs
        )
    }

    fun cachedTreeChildrenNamesForWrite(context: Context, parent: DocumentFile): Set<String> {
        return cachedTreeChildrenNames(
            context = context,
            parent = parent,
            maxCacheAgeMs = treeWriteCacheValidateIntervalMs,
            allowReservedNames = true
        )
    }

    fun peekTreeChildrenNamesForWrite(parent: DocumentFile): Set<String>? {
        return treeChildCache.cachedNames(
            cacheKey = parent.uri.toString(),
            nowMs = System.currentTimeMillis(),
            maxCacheAgeMs = Long.MAX_VALUE,
            allowReservedNames = true
        )
    }

    fun refreshTreeChildren(context: Context, parent: DocumentFile): Collection<QueriedTreeChild> {
        return refreshTreeChildrenWithStatus(context, parent).children
    }

    fun refreshTreeChildrenWithStatus(
        context: Context,
        parent: DocumentFile
    ): TreeChildrenRefresh {
        val refreshedAtMs = System.currentTimeMillis()
        val queried = ManagedDownloadTreeChildQuery.queryChildrenWithStatus(
            context = context,
            parent = parent,
            onQueryFailure = onTreeQueryFailed
        )
        val result = stabilizeEmptyRefresh(
            parent = parent,
            queried = queried
        )
        rememberTreeChildren(
            parent = parent,
            children = result.children,
            refreshedAtMs = refreshedAtMs,
            isComplete = result.isComplete
        )
        return TreeChildrenRefresh(
            children = result.children,
            isComplete = result.isComplete,
            requiresEmptyConfirmation = queried.isComplete && queried.children.isEmpty() && !result.isComplete
        )
    }

    fun treeChildrenForWrite(
        context: Context,
        parent: DocumentFile
    ): TreeChildrenRefresh {
        return refreshTreeChildrenWithStatus(context, parent)
    }

    data class TreeChildrenRefresh(
        val children: List<QueriedTreeChild>,
        val isComplete: Boolean,
        val requiresEmptyConfirmation: Boolean = false
    )

    fun cachedTreeChildren(
        context: Context,
        parent: DocumentFile,
        maxCacheAgeMs: Long
    ): Collection<QueriedTreeChild> {
        val cacheKey = parent.uri.toString()
        val now = System.currentTimeMillis()
        treeChildCache.cachedChildren(
            cacheKey = cacheKey,
            nowMs = now,
            maxCacheAgeMs = maxCacheAgeMs
        )?.let { return it }
        return refreshTreeChildren(context, parent)
    }

    fun cachedTreeChild(
        context: Context,
        parent: DocumentFile,
        childName: String,
        maxCacheAgeMs: Long = treeWriteCacheValidateIntervalMs
    ): QueriedTreeChild? {
        treeChildCache.cachedChild(
            cacheKey = parent.uri.toString(),
            childName = childName,
            nowMs = System.currentTimeMillis(),
            maxCacheAgeMs = maxCacheAgeMs
        )?.let { return it }
        return cachedTreeChildren(context, parent, maxCacheAgeMs)
            .firstOrNull { child -> child.name == childName }
    }

    fun cachedTreeChildForWrite(
        context: Context,
        parent: DocumentFile,
        childName: String
    ): QueriedTreeChild? {
        // a failed provider query is incomplete, but its fallback entries are still useful
        peekTreeChildIncludingIncomplete(parent, childName)?.let { return it }
        return cachedTreeChild(context, parent, childName)
    }

    fun peekTreeChildren(parent: DocumentFile): Collection<QueriedTreeChild>? {
        return treeChildCache.peekChildren(parent.uri.toString())
    }

    fun cachedTreeChildrenIfFresh(
        parent: DocumentFile,
        maxCacheAgeMs: Long
    ): Collection<QueriedTreeChild>? {
        return treeChildCache.cachedChildren(
            cacheKey = parent.uri.toString(),
            nowMs = System.currentTimeMillis(),
            maxCacheAgeMs = maxCacheAgeMs
        )
    }

    fun peekTreeChildrenIncludingIncomplete(parent: DocumentFile): Collection<QueriedTreeChild>? {
        return treeChildCache.peekAllChildren(parent.uri.toString())
    }

    fun peekTreeChild(parent: DocumentFile, childName: String): QueriedTreeChild? {
        return treeChildCache.peekChild(
            cacheKey = parent.uri.toString(),
            childName = childName,
            includeIncomplete = false
        )
    }

    fun peekTreeChildIncludingIncomplete(
        parent: DocumentFile,
        childName: String
    ): QueriedTreeChild? {
        return treeChildCache.peekChild(
            cacheKey = parent.uri.toString(),
            childName = childName,
            includeIncomplete = true
        )
    }

    fun peekTreeChildByReference(
        parent: DocumentFile,
        reference: String,
        includeIncomplete: Boolean = false
    ): QueriedTreeChild? {
        return treeChildCache.peekChildByReference(
            cacheKey = parent.uri.toString(),
            reference = reference,
            includeIncomplete = includeIncomplete
        )
    }

    fun rememberTreeChildren(
        parent: DocumentFile,
        children: Collection<QueriedTreeChild>,
        refreshedAtMs: Long,
        isComplete: Boolean
    ): Set<String> {
        return treeChildCache.rememberChildren(
            cacheKey = parent.uri.toString(),
            children = children,
            refreshedAtMs = refreshedAtMs,
            isComplete = isComplete
        )
    }

    fun rememberTreeChildName(
        parent: DocumentFile,
        childName: String,
        isReservation: Boolean = true
    ) {
        treeChildCache.rememberChildName(
            cacheKey = parent.uri.toString(),
            childName = childName,
            refreshedAtMs = System.currentTimeMillis(),
            isReservation = isReservation
        )
    }

    fun rememberTreeChild(parent: DocumentFile, child: QueriedTreeChild) {
        treeChildCache.rememberChild(
            cacheKey = parent.uri.toString(),
            child = child,
            refreshedAtMs = System.currentTimeMillis()
        )
    }

    fun rememberTreeChild(parent: DocumentFile, entry: StoredEntry) {
        val childUri = runCatching { entry.reference.toUri() }.getOrNull() ?: return
        updateRememberedTreeChild(
            parent = parent,
            childName = entry.name,
            documentUri = childUri,
            sizeBytes = entry.sizeBytes,
            lastModifiedMs = entry.lastModifiedMs,
            isDirectory = entry.isDirectory
        )
    }

    fun updateRememberedTreeChild(
        parent: DocumentFile,
        childName: String,
        documentUri: Uri,
        sizeBytes: Long,
        lastModifiedMs: Long,
        isDirectory: Boolean
    ) {
        rememberTreeChild(
            parent = parent,
            child = QueriedTreeChild(
                name = childName,
                documentUri = documentUri,
                sizeBytes = sizeBytes,
                lastModifiedMs = lastModifiedMs,
                isDirectory = isDirectory
            )
        )
    }

    fun reserveUniqueTreeChildName(
        context: Context,
        parent: DocumentFile,
        desiredName: String
    ): String {
        val cacheKey = parent.uri.toString()
        val lock = childNameReservationLocks[(cacheKey.hashCode() and Int.MAX_VALUE) % childNameReservationLocks.size]
        return synchronized(lock) {
            ManagedDownloadStorageNaming.createUniqueAudioName(
                existingNames = peekTreeChildrenNamesForWrite(parent)
                    ?: cachedTreeChildrenNamesForWrite(context, parent),
                desiredName = desiredName
            )
                .also { reservedName -> rememberTreeChildName(parent, reservedName) }
        }
    }

    fun forgetTreeChildName(parent: DocumentFile, childName: String) {
        forgetTreeChildName(parent.uri.toString(), childName)
    }

    fun forgetTreeChildName(cacheKey: String, childName: String) {
        treeChildCache.forgetChildName(
            cacheKey = cacheKey,
            childName = childName,
            refreshedAtMs = System.currentTimeMillis()
        )
    }

    fun forgetDeletedReferences(deletedReferences: Set<String>) {
        if (deletedReferences.isEmpty()) return
        deletedReferences
            .filter { reference -> reference.startsWith("/") }
            .forEach { reference ->
                val file = File(reference)
                val parent = file.parentFile ?: return@forEach
                forgetFileChildName(parent, file.name)
                if (parent.name == DOWNLOAD_TEMPORARY_DIR_NAME && pendingAudioWriteNames.isPendingAudioWriteName(file.name)) {
                    val root = parent.parentFile ?: return@forEach
                    fileChildNameCache.forgetName(root, pendingAudioWriteNames.logicalAudioName(file.name), file)
                }
            }

        val deletedContentReferences = deletedReferences
            .filterNot { reference -> reference.startsWith("/") }
            .toSet()
        if (deletedContentReferences.isEmpty()) return

        treeChildCache.forgetChildrenByReference(deletedContentReferences, ::forgetTreeChildName)
    }

    fun clear() {
        treeChildCache.clear()
        fileChildNameCache.clear()
        consecutiveEmptyRefreshes.clear()
    }

    fun toDocumentFile(
        context: Context,
        parent: DocumentFile,
        child: QueriedTreeChild
    ): DocumentFile? {
        val singleDocument = DocumentFile.fromSingleUri(context, child.documentUri) ?: return null
        return try {
            val treeDocument = toTreeDocumentFile(
                context = context,
                parent = parent,
                child = singleDocument
            )
            if (child.isDirectory) {
                treeDocument
            } else {
                treeDocument ?: singleDocument
            }
        } catch (error: SecurityException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    fun toTreeDocumentFile(
        context: Context,
        parent: DocumentFile,
        child: DocumentFile
    ): DocumentFile? {
        return try {
            val childDocumentId = try {
                DocumentsContract.getDocumentId(child.uri)
            } catch (error: SecurityException) {
                throw error
            } catch (_: Exception) {
                null
            } ?: return null
            val treeDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                parent.uri,
                childDocumentId
            )
            val treeDocument = DocumentFile.fromTreeUri(context, treeDocumentUri)
                ?.takeIf { wrapper -> documentIdOrNull(wrapper.uri) == childDocumentId }
            treeDocument ?: DocumentFile.fromSingleUri(context, treeDocumentUri)
                ?.takeIf { wrapper -> documentIdOrNull(wrapper.uri) == childDocumentId }
        } catch (error: SecurityException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    fun toTreeDocumentFileOrEnumerated(
        context: Context,
        parent: DocumentFile,
        child: DocumentFile
    ): DocumentFile? {
        // the provider-returned URI is the only trustworthy child identity
        return toTreeDocumentFile(context, parent, child)
    }

    private fun documentIdOrNull(uri: Uri): String? {
        return try {
            DocumentsContract.getDocumentId(uri)
        } catch (error: SecurityException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }


    private fun cachedTreeChildrenNames(
        context: Context,
        parent: DocumentFile,
        maxCacheAgeMs: Long,
        allowReservedNames: Boolean = false
    ): Set<String> {
        val cacheKey = parent.uri.toString()
        val now = System.currentTimeMillis()
        treeChildCache.cachedNames(
            cacheKey = cacheKey,
            nowMs = now,
            maxCacheAgeMs = maxCacheAgeMs,
            allowReservedNames = allowReservedNames
        )?.let { return it }
        val refreshed = stabilizeEmptyRefresh(
            parent = parent,
            queried = ManagedDownloadTreeChildQuery.queryChildrenWithStatus(
                context = context,
                parent = parent,
                onQueryFailure = onTreeQueryFailed
            )
        )
        return rememberTreeChildren(
            parent = parent,
            children = refreshed.children,
            refreshedAtMs = now,
            isComplete = refreshed.isComplete
        )
    }

    private fun stabilizeEmptyRefresh(
        parent: DocumentFile,
        queried: ManagedDownloadTreeChildQuery.QueryResult
    ): ManagedDownloadTreeChildQuery.QueryResult {
        val cacheKey = parent.uri.toString()
        val previous = treeChildCache.peekAllChildren(cacheKey).orEmpty().toList()
        if (!queried.isComplete || queried.children.isNotEmpty() || previous.isEmpty()) {
            consecutiveEmptyRefreshes.remove(cacheKey)
            return queried
        }
        val count = synchronized(consecutiveEmptyRefreshes) {
            val next = (consecutiveEmptyRefreshes[cacheKey] ?: 0) + 1
            consecutiveEmptyRefreshes[cacheKey] = next
            while (consecutiveEmptyRefreshes.size > ManagedDownloadTreeChildCache.MAX_CACHED_PARENT_COUNT) {
                val victim = consecutiveEmptyRefreshes.keys.firstOrNull { it != cacheKey } ?: break
                consecutiveEmptyRefreshes.remove(victim)
            }
            next
        }
        if (count < EMPTY_REFRESH_CONFIRMATION_COUNT) {
            return ManagedDownloadTreeChildQuery.QueryResult(
                children = previous,
                state = ManagedDownloadTreeChildQuery.State.LOADING
            )
        }
        consecutiveEmptyRefreshes.remove(cacheKey)
        return queried
    }

    companion object {
        private const val EMPTY_REFRESH_CONFIRMATION_COUNT = 2

        fun mergeTreeChildNamesAfterRefresh(
            refreshedNames: Collection<String>,
            cachedNames: Collection<String>?,
            cachedNamesComplete: Boolean?,
            refreshedComplete: Boolean
        ): TreeChildNameRefresh {
            val refresh = TreeChildNameRefreshMerger.mergeAfterRefresh(
                refreshedNames = refreshedNames,
                cachedNames = cachedNames,
                cachedNamesComplete = cachedNamesComplete,
                refreshedComplete = refreshedComplete
            )
            return TreeChildNameRefresh(
                names = refresh.names,
                isComplete = refresh.isComplete
            )
        }
    }
}

internal fun resolveTreeChildDocumentFile(
    child: QueriedTreeChild,
    treeDocumentFile: () -> DocumentFile?,
    singleDocumentFile: () -> DocumentFile?
): DocumentFile? {
    return if (child.isDirectory) {
        // directory wrappers need tree permissions because sidecar writes create children
        treeDocumentFile()
    } else {
        // file reads work with single-document wrappers, including opaque document IDs
        singleDocumentFile() ?: treeDocumentFile()
    }
}
