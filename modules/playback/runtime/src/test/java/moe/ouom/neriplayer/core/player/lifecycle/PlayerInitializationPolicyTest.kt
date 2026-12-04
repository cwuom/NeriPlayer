package moe.ouom.neriplayer.core.player.lifecycle

import moe.ouom.neriplayer.core.player.lifecycle.engine.shouldEnableFloatPlaybackOutput
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerInitializationPolicyTest {
    @Test
    fun `an initialized session wins over a concurrent initialization attempt`() {
        assertEquals(
            "initialize(): ignored because already initialized",
            initializationIgnoreReason(initialized = true, inProgress = true)
        )
        assertEquals(
            "initialize(): ignored because initialization is already running",
            initializationIgnoreReason(initialized = false, inProgress = true)
        )
        assertNull(initializationIgnoreReason(initialized = false, inProgress = false))
    }

    @Test
    fun `cache remains available for positive and unlimited budgets`() {
        assertFalse(shouldUsePlaybackMediaCache(0L))
        assertTrue(shouldUsePlaybackMediaCache(128L))
        assertTrue(shouldUsePlaybackMediaCache(CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES))
        assertFalse(shouldUsePlaybackMediaCache(-2L))
    }

    @Test
    fun `missing preference snapshot leaves the cache limit unknown instead of using the default`() {
        val fallback = PlaybackPreferenceSnapshot()

        val (preferences, limit) = fallbackStartupPreferences(cached = null) { fallback }

        assertEquals(fallback, preferences)
        assertNull(limit)
    }

    @Test
    fun `cached preference snapshot supplies the user's cache limit`() {
        val cached = PlaybackPreferenceSnapshot(maxCacheSizeBytes = CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES)

        val (preferences, limit) = fallbackStartupPreferences(cached) { error("cached snapshot must win") }

        assertEquals(cached, preferences)
        assertEquals(CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES, limit)
    }

    @Test
    fun `startup cache limit normalization keeps an unknown limit unknown`() {
        assertNull(normalizeStartupCacheLimit(null))
        assertEquals(CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES, normalizeStartupCacheLimit(-1L))
        assertEquals(0L, normalizeStartupCacheLimit(-2L))
        assertEquals(CacheSizePolicy.MAX_FINITE_CACHE_SIZE_BYTES, normalizeStartupCacheLimit(Long.MAX_VALUE))
    }

    @Test
    fun `USB exclusive output preserves integer PCM when high resolution is enabled`() {
        assertFalse(shouldEnableFloatPlaybackOutput(false, false))
        assertFalse(shouldEnableFloatPlaybackOutput(false, true))
        assertTrue(shouldEnableFloatPlaybackOutput(true, false))
        assertFalse(shouldEnableFloatPlaybackOutput(true, true))
    }
}
