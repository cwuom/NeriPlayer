package moe.ouom.neriplayer.core.player.runtime.prefetch


import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GenericUrlPrefetchCacheTest {
    @Test
    fun `invalid keys and capacity are rejected while refresh keeps the newer entry`() {
        assertThrows(IllegalArgumentException::class.java) { GenericUrlPrefetchCache(maxEntries = 0) }
        val cache = GenericUrlPrefetchCache(maxEntries = 1)
        val first = SongUrlResult.Success("https://audio.example/first")
        val updated = SongUrlResult.Success("https://audio.example/updated")
        assertThrows(IllegalArgumentException::class.java) { cache.put(" ", first, 0L) }
        cache.put("song", first, nowMs = 0L, ttlMsOverride = 1L)
        cache.put("song", updated, nowMs = 1L, ttlMsOverride = 100L)
        assertEquals(updated, cache.consume("song", 100L))
    }

    @Test
    fun `non positive remote sizes use the bounded prefetch default`() {
        assertEquals(GENERIC_MEDIA_PREFETCH_BYTES, resolveGenericMediaPrefetchBytes(0L))
        assertEquals(GENERIC_MEDIA_PREFETCH_BYTES, resolveGenericMediaPrefetchBytes(-1L))
    }
    @Test
    fun `generic media prefetch follows the final playback cache key`() {
        val genericKey = "song-generic"
        val overrideKey = "song-final-representation"

        assertEquals(
            overrideKey,
            resolveGenericMediaPrefetchCacheKey(
                genericKey,
                SongUrlResult.Success(url = "https://example.test/audio", cacheKeyOverride = overrideKey)
            )
        )
        assertEquals(
            genericKey,
            resolveGenericMediaPrefetchCacheKey(
                genericKey,
                SongUrlResult.Success(url = "https://example.test/audio")
            )
        )
    }

    @Test
    fun `generic media prefetch stays bounded and never becomes a tiny request`() {
        assertEquals(256L * 1024L, resolveGenericMediaPrefetchBytes(128L * 1024L))
        assertEquals(512L * 1024L, resolveGenericMediaPrefetchBytes(512L * 1024L))
        assertEquals(GENERIC_MEDIA_PREFETCH_BYTES, resolveGenericMediaPrefetchBytes(null))
        assertEquals(
            GENERIC_MEDIA_PREFETCH_BYTES,
            resolveGenericMediaPrefetchBytes(GENERIC_MEDIA_PREFETCH_BYTES * 2L)
        )
    }

    @Test
    fun durationBasedTtlCoversTheCurrentTrackWithAnUpperBound() {
        assertEquals(210_000L, resolveGenericUrlPrefetchTtlMs(180_000L))
        assertEquals(GENERIC_URL_PREFETCH_MAX_TTL_MS, resolveGenericUrlPrefetchTtlMs(900_000L))
        assertEquals(GENERIC_URL_PREFETCH_TTL_MS, resolveGenericUrlPrefetchTtlMs(0L))
    }

    @Test
    fun consume_returnsFreshEntryOnlyOnce() {
        val cache = GenericUrlPrefetchCache(ttlMs = 90L)
        val result = SongUrlResult.Success(url = "https://audio.example/track")

        cache.put(key = "track", result = result, nowMs = 10L)

        assertEquals(result, cache.consume(key = "track", nowMs = 99L))
        assertNull(cache.consume(key = "track", nowMs = 99L))
    }

    @Test
    fun consume_discardsExpiredEntry() {
        val cache = GenericUrlPrefetchCache(ttlMs = 90L)
        cache.put(
            key = "track",
            result = SongUrlResult.Success(url = "https://audio.example/track"),
            nowMs = 10L
        )

        assertNull(cache.consume(key = "track", nowMs = 100L))
        assertFalse(cache.containsFresh(key = "track", nowMs = 100L))
    }

    @Test
    fun containsFresh_removesExpiredEntry() {
        val cache = GenericUrlPrefetchCache(ttlMs = 90L)
        cache.put(
            key = "track",
            result = SongUrlResult.Success(url = "https://audio.example/track"),
            nowMs = 10L
        )

        assertTrue(cache.containsFresh(key = "track", nowMs = 99L))
        assertFalse(cache.containsFresh(key = "track", nowMs = 100L))
        assertNull(cache.consume(key = "track", nowMs = 99L))
    }

    @Test
    fun definitiveFailure_blocksPrefetchUntilExpiryWithoutBeingHandedOver() {
        val cache = GenericUrlPrefetchCache(ttlMs = 90L)

        cache.putDefinitiveFailure(key = "track", nowMs = 10L)

        assertTrue(cache.containsFresh(key = "track", nowMs = 99L))
        assertTrue(cache.isDefinitiveFailure(key = "track", nowMs = 99L))
        assertNull(cache.consume(key = "track", nowMs = 99L))
        assertTrue("consume keeps the refusal", cache.isDefinitiveFailure(key = "track", nowMs = 99L))
        assertFalse(cache.isDefinitiveFailure(key = "track", nowMs = 100L))
        assertFalse(cache.containsFresh(key = "track", nowMs = 100L))
    }

    @Test
    fun definitiveFailure_isReplacedByAResolvedUrl() {
        val cache = GenericUrlPrefetchCache(ttlMs = 90L)
        val result = SongUrlResult.Success(url = "https://audio.example/track")
        cache.putDefinitiveFailure(key = "track", nowMs = 10L)

        cache.put(key = "track", result = result, nowMs = 20L)

        assertFalse(cache.isDefinitiveFailure(key = "track", nowMs = 21L))
        assertEquals(result, cache.consume(key = "track", nowMs = 21L))
        assertFalse(cache.isDefinitiveFailure(key = "missing", nowMs = 21L))
    }

    @Test
    fun constructor_rejectsNonPositiveTtl() {
        assertThrows(IllegalArgumentException::class.java) {
            GenericUrlPrefetchCache(ttlMs = 0L)
        }
    }

    @Test
    fun put_evictsOldestEntryWhenCapacityIsReached() {
        val cache = GenericUrlPrefetchCache(ttlMs = 90L, maxEntries = 2)
        cache.put("first", SongUrlResult.Success("https://audio.example/first"), nowMs = 10L)
        cache.put("second", SongUrlResult.Success("https://audio.example/second"), nowMs = 20L)

        cache.put("third", SongUrlResult.Success("https://audio.example/third"), nowMs = 30L)

        assertNull(cache.consume("first", nowMs = 31L))
        assertTrue(cache.containsFresh("second", nowMs = 31L))
        assertTrue(cache.containsFresh("third", nowMs = 31L))
    }
}
