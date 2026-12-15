package moe.ouom.neriplayer.data.local.media

import moe.ouom.neriplayer.data.local.media.document.CONSECUTIVE_EMPTY_REFRESH_CACHE_LIMIT
import moe.ouom.neriplayer.data.local.media.document.DocumentTreeCache
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class LocalMediaDocumentRefreshTrimTest {
    private val cache = DocumentTreeCache()
    private val counters get() = cache.emptyRefreshCounts()

    @Before
    @After
    fun clearRefreshCounters() {
        cache.invalidateSafReadCaches()
    }

    @Test
    fun `counters within the cache limit are left alone`() {
        fill(CONSECUTIVE_EMPTY_REFRESH_CACHE_LIMIT)
        val before = HashMap(counters)

        cache.trimConsecutiveEmptyDocumentRefreshes(keepKey = "tree|0")

        assertEquals(before, HashMap(counters))
    }

    @Test
    fun `excess counters are trimmed back to the limit without dropping the kept key`() {
        val limit = CONSECUTIVE_EMPTY_REFRESH_CACHE_LIMIT
        fill(limit + 3)
        val kept = counters.keys.first()
        val keptCount = counters.getValue(kept)

        cache.trimConsecutiveEmptyDocumentRefreshes(keepKey = kept)

        assertEquals(limit, counters.size)
        assertEquals(keptCount, counters[kept])
    }

    private fun fill(count: Int) {
        repeat(count) { index -> cache.setEmptyRefreshCount("tree|$index", index % 5 + 1) }
    }
}
