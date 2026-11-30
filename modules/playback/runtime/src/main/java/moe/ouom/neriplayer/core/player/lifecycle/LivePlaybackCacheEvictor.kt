@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import androidx.media3.common.C
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet

internal class LivePlaybackCacheEvictor(private var maxBytes: Long) : CacheEvictor {
    private data class Entry(val span: CacheSpan, val order: Long)
    private var order = 0L
    private var bytes = 0L
    private val entries = TreeSet(compareBy<Entry> { it.span.lastTouchTimestamp }.thenBy { it.order })
    private val byPosition = mutableMapOf<Pair<String, Long>, Entry>()

    override fun requiresCacheSpanTouches(): Boolean = true
    override fun onCacheInitialized() = Unit

    fun updateLimit(cache: Cache, limit: Long) = synchronized(cache) {
        maxBytes = limit
        evict(cache, 0L)
    }

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) evict(cache, length)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        val entry = Entry(span, order++)
        byPosition[span.key to span.position] = entry
        entries.add(entry)
        bytes += span.length
        evict(cache, 0L)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        val entry = byPosition.remove(span.key to span.position) ?: return
        entries.remove(entry)
        bytes -= entry.span.length
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    private fun evict(cache: Cache, requiredBytes: Long) {
        // 禁用缓存只停止后续读写，已有音频留待重新启用或用户显式清理
        if (maxBytes <= 0L) return
        while (entries.isNotEmpty() && (bytes > maxBytes || requiredBytes > maxBytes - bytes)) {
            val oldest = entries.first()
            cache.removeSpan(oldest.span)
            // 删除失败时不阻塞播放，也不继续循环删除其它资源
            if (oldest in entries) break
        }
    }
}
