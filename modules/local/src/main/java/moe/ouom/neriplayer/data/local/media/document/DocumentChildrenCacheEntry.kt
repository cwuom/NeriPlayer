package moe.ouom.neriplayer.data.local.media.document

import moe.ouom.neriplayer.data.local.media.DOCUMENT_CHILDREN_CACHE_TTL_MS
import moe.ouom.neriplayer.data.local.media.DOCUMENT_CHILDREN_INCOMPLETE_CACHE_TTL_MS

data class DocumentChildrenCacheEntry(
    val children: List<DocumentChild>,
    val cachedAtMs: Long,
    val isComplete: Boolean
) {
    fun isFresh(nowMs: Long): Boolean {
        val ttlMs = if (isComplete) {
            DOCUMENT_CHILDREN_CACHE_TTL_MS
        } else {
            DOCUMENT_CHILDREN_INCOMPLETE_CACHE_TTL_MS
        }
        return nowMs - cachedAtMs <= ttlMs
    }
}
