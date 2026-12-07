package moe.ouom.neriplayer.core.player.runtime.prefetch

import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

const val GENERIC_URL_PREFETCH_TTL_MS = 90_000L
const val GENERIC_URL_PREFETCH_MAX_TTL_MS = 10L * 60L * 1000L
private const val GENERIC_URL_PREFETCH_MAX_ENTRIES = 16

class GenericUrlPrefetchCache(
    private val ttlMs: Long = GENERIC_URL_PREFETCH_TTL_MS,
    private val maxEntries: Int = GENERIC_URL_PREFETCH_MAX_ENTRIES
) {
    private data class Entry(
        // null 表示服务端已明确拒绝这首，只用来挡住重复预取，不会当成地址交出
        val result: SongUrlResult.Success?,
        val expiresAtMs: Long
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    init {
        require(ttlMs > 0L) { "ttlMs must be positive" }
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    fun put(
        key: String,
        result: SongUrlResult.Success,
        nowMs: Long,
        ttlMsOverride: Long? = null
    ) = store(key, result, nowMs, ttlMsOverride)

    /** 记下服务端已明确拒绝的曲目，有效期和地址一样 */
    fun putDefinitiveFailure(
        key: String,
        nowMs: Long,
        ttlMsOverride: Long? = null
    ) = store(key, result = null, nowMs, ttlMsOverride)

    private fun store(
        key: String,
        result: SongUrlResult.Success?,
        nowMs: Long,
        ttlMsOverride: Long?
    ) {
        require(key.isNotBlank()) { "prefetch cache key must not be blank" }
        evictExpiredAndOldestEntries(key, nowMs)
        val effectiveTtlMs = (ttlMsOverride ?: ttlMs)
            .coerceIn(1L, GENERIC_URL_PREFETCH_MAX_TTL_MS)
        entries[key] = Entry(result, expiresAtMs = nowMs + effectiveTtlMs)
    }

    private fun evictExpiredAndOldestEntries(key: String, nowMs: Long) {
        entries.entries.removeIf { (_, entry) -> nowMs >= entry.expiresAtMs }
        if (!entries.containsKey(key) && entries.size >= maxEntries) {
            entries.entries.minByOrNull { it.value.expiresAtMs }?.let { oldest ->
                entries.remove(oldest.key, oldest.value)
            }
        }
    }

    fun containsFresh(key: String, nowMs: Long): Boolean {
        val entry = entries[key] ?: return false
        if (nowMs < entry.expiresAtMs) return true
        entries.remove(key, entry)
        return false
    }

    fun isDefinitiveFailure(key: String, nowMs: Long): Boolean {
        val entry = entries[key] ?: return false
        return entry.result == null && nowMs < entry.expiresAtMs
    }

    fun consume(key: String, nowMs: Long): SongUrlResult.Success? {
        val entry = entries[key] ?: return null
        // 拒绝记录留在缓存里继续挡住重复预取，只有地址会被取走
        val result = entry.result ?: return null
        if (!entries.remove(key, entry)) return null
        return if (nowMs < entry.expiresAtMs) result else null
    }

    fun clear() {
        entries.clear()
    }
}
