package moe.ouom.neriplayer.widget

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class InstalledWidgetIdCacheTest {
    private val cache = InstalledWidgetIdCache()
    private val queries = mutableListOf<Class<*>>()

    @Test
    fun `each provider is queried once until it is invalidated`() {
        assertArrayEquals(IntArray(0), ids(FULL))
        assertArrayEquals(IntArray(0), ids(FULL))
        assertArrayEquals(intArrayOf(3), ids(COMPACT, intArrayOf(3)))
        assertArrayEquals(intArrayOf(3), ids(COMPACT, intArrayOf(9)))

        cache.invalidate(COMPACT)

        assertArrayEquals(IntArray(0), ids(FULL, intArrayOf(5)))
        assertArrayEquals(intArrayOf(9), ids(COMPACT, intArrayOf(9)))
        assertEquals(listOf(FULL, COMPACT, COMPACT), queries)
    }

    @Test
    fun `ids queried across an invalidation are returned but not kept`() {
        val stale = cache.ids(FULL) {
            queries += FULL
            cache.invalidate(FULL)
            IntArray(0)
        }

        assertArrayEquals(IntArray(0), stale)
        assertArrayEquals(intArrayOf(7), ids(FULL, intArrayOf(7)))
        assertArrayEquals(intArrayOf(7), ids(FULL, intArrayOf(8)))
        assertEquals(listOf(FULL, FULL), queries)
    }

    private fun ids(provider: Class<*>, installed: IntArray = IntArray(0)): IntArray =
        cache.ids(provider) {
            queries += provider
            installed
        }

    private companion object {
        val FULL = NeriPlayerPlaybackWidgetProvider::class.java
        val COMPACT = NeriPlayerCompactWidgetProvider::class.java
    }
}
