package moe.ouom.neriplayer.data.local.media.document

import moe.ouom.neriplayer.data.local.media.DOCUMENT_CHILDREN_CACHE_LIMIT
import moe.ouom.neriplayer.data.local.media.DOCUMENT_CHILDREN_CACHE_TTL_MS
import moe.ouom.neriplayer.data.local.media.DOCUMENT_NAVIGATION_CACHE_LIMIT
import moe.ouom.neriplayer.data.local.media.EMPTY_DOCUMENT_REFRESH_CONFIRMATION_COUNT
import moe.ouom.neriplayer.data.local.media.LocalDocumentNavigation
import moe.ouom.neriplayer.data.local.media.cover.CoverLookupCache
import moe.ouom.neriplayer.data.local.media.cover.DirectoryFileIndexCache
import moe.ouom.neriplayer.data.local.media.isDocumentChildrenCacheSizeAllowed
import moe.ouom.neriplayer.data.local.media.isDocumentChildrenCacheTotalWithinBudget
import moe.ouom.neriplayer.data.local.media.lyrics.LyricsLookupCache
import java.io.File
import moe.ouom.neriplayer.data.identity.stableKey as songStableKey
import moe.ouom.neriplayer.data.model.SongItem
import android.net.Uri
import androidx.annotation.VisibleForTesting
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap

internal const val CONSECUTIVE_EMPTY_REFRESH_CACHE_LIMIT = 512

internal class DocumentTreeCache {
    private val documentChildrenCache = object : LinkedHashMap<String, DocumentChildrenCacheEntry>(
        DOCUMENT_CHILDREN_CACHE_LIMIT,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, DocumentChildrenCacheEntry>
        ): Boolean {
            return size > DOCUMENT_CHILDREN_CACHE_LIMIT
        }
    }

    private val consecutiveEmptyDocumentRefreshes = ConcurrentHashMap<String, Int>()

    private val documentNavigationCache = object : LinkedHashMap<String, DocumentNavigationCacheEntry>(
        DOCUMENT_NAVIGATION_CACHE_LIMIT,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, DocumentNavigationCacheEntry>
        ): Boolean {
            return size > DOCUMENT_NAVIGATION_CACHE_LIMIT
        }
    }

    private fun rememberDocumentChildrenCacheEntryLocked(
        cacheKey: String,
        children: List<DocumentChild>,
        cachedAtMs: Long,
        isComplete: Boolean
    ) {
        if (!isDocumentChildrenCacheSizeAllowed(children.size)) {
            documentChildrenCache.remove(cacheKey)
            return
        }
        documentChildrenCache[cacheKey] = DocumentChildrenCacheEntry(
            children = children,
            cachedAtMs = cachedAtMs,
            isComplete = isComplete
        )
        while (!isDocumentChildrenCacheTotalWithinBudget(documentChildrenCacheTotalChildren())) {
            val victim = documentChildrenCache.entries
                .firstOrNull { entry -> entry.key != cacheKey }
                ?.key
                ?: break
            documentChildrenCache.remove(victim)
        }
        if (!isDocumentChildrenCacheTotalWithinBudget(documentChildrenCacheTotalChildren())) {
            documentChildrenCache.remove(cacheKey)
        }
    }

    private fun documentChildrenCacheTotalChildren(): Int {
        return documentChildrenCache.values.sumOf { entry -> entry.children.size }
    }

    internal fun stabilizeDocumentChildrenRefresh(
        baseUri: Uri,
        parentDocumentId: String,
        result: DocumentChildrenQueryResult
    ): DocumentChildrenQueryResult {
        val cacheKey = documentParentCacheKey(baseUri, parentDocumentId)
        val previous = synchronized(documentChildrenCache) {
            documentChildrenCache[cacheKey]?.children.orEmpty()
        }
        if (!result.isComplete) {
            consecutiveEmptyDocumentRefreshes.remove(cacheKey)
            return DocumentChildrenQueryResult(
                children = mergeDocumentChildren(previous, result.children),
                isComplete = false
            )
        }
        if (result.children.isNotEmpty() || previous.isEmpty()) {
            consecutiveEmptyDocumentRefreshes.remove(cacheKey)
            return result
        }
        val count = consecutiveEmptyDocumentRefreshes.merge(cacheKey, 1) { current, _ -> current + 1 }
            ?: 1
        trimConsecutiveEmptyDocumentRefreshes(cacheKey)
        if (count < EMPTY_DOCUMENT_REFRESH_CONFIRMATION_COUNT) {
            return DocumentChildrenQueryResult(
                children = previous,
                isComplete = false
            )
        }
        consecutiveEmptyDocumentRefreshes.remove(cacheKey)
        return result
    }

    internal fun trimConsecutiveEmptyDocumentRefreshes(keepKey: String) {
        val excess = consecutiveEmptyDocumentRefreshes.size -
            CONSECUTIVE_EMPTY_REFRESH_CACHE_LIMIT
        if (excess <= 0) return
        var removed = 0
        consecutiveEmptyDocumentRefreshes.keys.forEach { key ->
            if (removed >= excess) return@forEach
            if (key == keepKey) return@forEach
            if (consecutiveEmptyDocumentRefreshes.remove(key) != null) {
                removed++
            }
        }
    }

    internal fun cacheDocumentChildren(
        baseUri: Uri,
        parentDocumentId: String?,
        children: List<DocumentChild>,
        isComplete: Boolean = true
    ) {
        val resolvedParentId = parentDocumentId?.takeIf(String::isNotBlank) ?: return
        val cacheKey = documentParentCacheKey(baseUri, resolvedParentId)
        synchronized(documentChildrenCache) {
            val oldEntry = documentChildrenCache[cacheKey]
            val mergedChildren = if (isComplete) {
                children
            } else {
                mergeDocumentChildren(oldEntry?.children.orEmpty(), children)
            }
            if (!isDocumentChildrenCacheSizeAllowed(mergedChildren.size)) {
                // 巨型目录只保留本轮结果，避免把整棵目录长期复制到内存
                documentChildrenCache.remove(cacheKey)
                return
            }
            rememberDocumentChildrenCacheEntryLocked(
                cacheKey = cacheKey,
                children = mergedChildren,
                cachedAtMs = System.currentTimeMillis(),
                isComplete = isComplete
            )
        }
    }

    internal fun invalidateSafReadCaches() {
        synchronized(documentChildrenCache) {
            documentChildrenCache.clear()
        }
        consecutiveEmptyDocumentRefreshes.clear()
        synchronized(documentNavigationCache) {
            documentNavigationCache.clear()
        }
    }

    internal fun invalidateDocumentChildrenCache(baseUri: Uri, parentDocumentId: String) {
        val cacheKey = documentParentCacheKey(baseUri, parentDocumentId)
        synchronized(documentChildrenCache) {
            documentChildrenCache.remove(cacheKey)
        }
        consecutiveEmptyDocumentRefreshes.remove(cacheKey)
    }

    internal fun cachedDocumentChildren(
        baseUri: Uri,
        parentDocumentId: String
    ): List<DocumentChild> {
        val cacheKey = documentParentCacheKey(baseUri, parentDocumentId)
        return synchronized(documentChildrenCache) {
            documentChildrenCache[cacheKey]
                ?.takeIf { entry ->
                    entry.isFresh(System.currentTimeMillis())
                }
                ?.children
                .orEmpty()
        }
    }

    internal fun isDocumentChildrenLookupComplete(baseUri: Uri, parentDocumentId: String): Boolean {
        val cacheKey = documentParentCacheKey(baseUri, parentDocumentId)
        return synchronized(documentChildrenCache) {
            documentChildrenCache[cacheKey]?.let { it.isComplete && it.isFresh(System.currentTimeMillis()) } == true
        }
    }

    internal fun rememberDocumentChild(
        baseUri: Uri,
        parentDocumentId: String,
        child: DocumentChild
    ) {
        val cacheKey = documentParentCacheKey(baseUri, parentDocumentId)
        synchronized(documentChildrenCache) {
            val childrenByUri = LinkedHashMap<String, DocumentChild>()
            documentChildrenCache[cacheKey]
                ?.children
                .orEmpty()
                .forEach { cached -> childrenByUri[cached.uri] = cached }
            childrenByUri[child.uri] = child
            if (!isDocumentChildrenCacheSizeAllowed(childrenByUri.size)) {
                documentChildrenCache.remove(cacheKey)
                return
            }
            rememberDocumentChildrenCacheEntryLocked(
                cacheKey = cacheKey,
                children = childrenByUri.values.toList(),
                cachedAtMs = System.currentTimeMillis(),
                isComplete = documentChildrenCache[cacheKey]?.isComplete ?: false
            )
        }
    }

    fun getFreshDocumentChildren(cacheKey: String): List<DocumentChild>? = synchronized(documentChildrenCache) {
        val cached = documentChildrenCache[cacheKey] ?: return@synchronized null
        if (cached.isFresh(System.currentTimeMillis())) return@synchronized cached.children
        documentChildrenCache.remove(cacheKey)
        null
    }

    fun readFreshCompleteChildren(baseUri: Uri, parentId: String): List<DocumentChild>? =
        synchronized(documentChildrenCache) {
            documentChildrenCache[documentParentCacheKey(baseUri, parentId)]
                ?.takeIf { entry -> entry.isComplete && entry.isFresh(System.currentTimeMillis()) }
                ?.children
        }

    @VisibleForTesting
    fun readDocumentChildrenEntry(cacheKey: String): DocumentChildrenCacheEntry? =
        synchronized(documentChildrenCache) { documentChildrenCache[cacheKey] }

    fun readFreshNavigationEntry(cacheKey: String): DocumentNavigationCacheEntry? = synchronized(documentNavigationCache) {
        val cached = documentNavigationCache[cacheKey] ?: return@synchronized null
        if (System.currentTimeMillis() - cached.cachedAtMs <= DOCUMENT_CHILDREN_CACHE_TTL_MS) return@synchronized cached
        documentNavigationCache.remove(cacheKey)
        null
    }

    fun rememberNavigation(cacheKey: String, navigation: LocalDocumentNavigation?) {
        synchronized(documentNavigationCache) {
            documentNavigationCache[cacheKey] = DocumentNavigationCacheEntry(
                navigation = navigation,
                cachedAtMs = System.currentTimeMillis()
            )
        }
    }

    @VisibleForTesting
    fun storeDocumentChildrenAt(cacheKey: String, children: List<DocumentChild>, cachedAtMs: Long, isComplete: Boolean) {
        synchronized(documentChildrenCache) {
            rememberDocumentChildrenCacheEntryLocked(cacheKey, children, cachedAtMs, isComplete)
        }
    }

    @VisibleForTesting
    fun expireDocumentChildrenEntry(cacheKey: String) {
        synchronized(documentChildrenCache) {
            val cached = documentChildrenCache[cacheKey]!!
            documentChildrenCache[cacheKey] = cached.copy(cachedAtMs = 0L)
        }
    }

    @VisibleForTesting
    fun hasNoDocumentChildrenEntries(): Boolean = synchronized(documentChildrenCache) { documentChildrenCache.isEmpty() }

    @VisibleForTesting
    fun setEmptyRefreshCount(key: String, count: Int) {
        consecutiveEmptyDocumentRefreshes[key] = count
    }

    @VisibleForTesting
    fun emptyRefreshCounts(): Map<String, Int> = HashMap(consecutiveEmptyDocumentRefreshes)
}

private fun localParentPathOf(song: SongItem): String? {
    val path = song.localFilePath?.takeIf(String::isNotBlank) ?: return null
    return File(path).parentFile?.absolutePath
}

internal fun removeCacheKeys(cache: MutableMap<String, *>, predicate: (String) -> Boolean) {
    synchronized(cache) { cache.keys.removeAll(predicate) }
}

internal class LocalAssetCacheInvalidation(
    private val coverCache: CoverLookupCache,
    private val directoryIndex: DirectoryFileIndexCache,
    private val documentCache: DocumentTreeCache,
    private val lyricsCache: LyricsLookupCache
) {
    internal fun clearLyricsLookupCache() {
        lyricsCache.clear()
        documentCache.invalidateSafReadCaches()
    }

    internal fun invalidateSongAssetCaches(song: SongItem) {
        val keyParts = setOf(
            song.songStableKey(),
            song.mediaUri.orEmpty(),
            song.localFilePath.orEmpty()
        ).filter(String::isNotBlank)
        if (keyParts.isEmpty()) return
        val localParentPath = localParentPathOf(song)
        val mentionsSong = { key: String -> keyParts.any(key::contains) }
        lyricsCache.removeKeys(mentionsSong)
        coverCache.removeLocalKeys(mentionsSong)
        coverCache.removeNearbyKeys(mentionsSong)
        coverCache.removeDirectoryKeys { key ->
            mentionsSong(key) || localParentPath != null && key.startsWith("$localParentPath|")
        }
        directoryIndex.removeKeys { key -> mentionsSong(key) || key == localParentPath }
    }

    internal fun clearCoverLookupCache() {
        coverCache.clear()
        directoryIndex.clear()
        documentCache.invalidateSafReadCaches()
    }
}
