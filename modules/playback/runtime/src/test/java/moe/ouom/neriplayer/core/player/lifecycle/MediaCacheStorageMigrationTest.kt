@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.url.CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY
import moe.ouom.neriplayer.core.player.url.cachedPlaybackDescriptorFromAudioInfo
import moe.ouom.neriplayer.core.player.url.readCachedPlaybackDescriptor
import moe.ouom.neriplayer.core.player.url.writeCachedPlaybackDescriptor
import moe.ouom.neriplayer.data.local.storage.source.PlaybackMediaCacheStorage
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MediaCacheStorageMigrationTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun renamedStoreReopensWithItsOriginalUidAudioAndMetadata() = runBlocking {
        val storage = PlaybackMediaCacheStorage(temporary.newFolder("files"), temporary.newFolder("cache"))
        val provider = provider()
        val old = SimpleCache(storage.legacyDirectory, NoOpCacheEvictor(), provider)
        val payload = byteArrayOf(1, 3, 5, 7)
        val oldUid: Long
        try {
            store(old, KEY, payload)
            oldUid = old.uid
        } finally {
            old.release()
        }

        val prepared = storage.prepare()
        val reopened = SimpleCache(prepared.activeDirectory, NoOpCacheEvictor(), provider)
        try {
            reopened.checkInitialization()
            assertEquals(oldUid, reopened.uid)
            assertArrayEquals(payload, bytes(reopened, KEY))
            assertEquals(descriptor(payload.size.toLong()), reopened.readCachedPlaybackDescriptor(KEY))
        } finally {
            reopened.release()
            provider.close()
        }
    }

    @Test
    fun absentCompleteResourceMovesInChunksWithAllMetadata() = withCaches { primary, legacy ->
        val payload = ByteArray(200_000) { (it % 113).toByte() }
        store(legacy, KEY, payload)
        legacy.applyContentMetadataMutations(KEY, ContentMetadataMutations().set("custom_extra", byteArrayOf(7, 9)))
        val metadata = legacy.getContentMetadata(KEY)

        val result = migrateRetainedMediaCacheResources(primary, legacy)

        assertEquals(1, result.copiedResources)
        assertEquals(payload.size.toLong(), result.copiedBytes)
        assertArrayEquals(payload, bytes(primary, KEY))
        assertEquals(metadata, primary.getContentMetadata(KEY))
        assertTrue("an imported song must not take space twice", legacy.keys.isEmpty())
    }

    @Test
    fun existingPrimaryResourceIsNeverOverwrittenByAnotherStore() = withCaches { primary, legacy ->
        store(primary, KEY, byteArrayOf(1, 2))
        store(legacy, KEY, byteArrayOf(8, 9, 10))
        val metadata = primary.getContentMetadata(KEY)

        val result = migrateRetainedMediaCacheResources(primary, legacy)

        assertEquals(0, result.copiedResources)
        assertEquals(1, result.skippedResources)
        assertArrayEquals(byteArrayOf(1, 2), bytes(primary, KEY))
        assertTrue("the copy nobody reads any more is gone", legacy.keys.isEmpty())
        assertEquals(metadata, primary.getContentMetadata(KEY))
    }

    @Test
    fun aBetterCopyInTheRetainedStoreIsNotThrownAwayForADowngradedOne() = withCaches { primary, legacy ->
        store(primary, KEY, byteArrayOf(1, 2), quality = "standard")
        store(legacy, KEY, byteArrayOf(8, 9, 10), quality = "lossless")

        migrateRetainedMediaCacheResources(primary, legacy)

        assertArrayEquals(byteArrayOf(1, 2), bytes(primary, KEY))
        assertArrayEquals(byteArrayOf(8, 9, 10), bytes(legacy, KEY))
    }

    @Test
    fun anImportCutShortByAKilledProcessStartsOver() = withCaches { primary, legacy ->
        val payload = ByteArray(200_000) { (it % 113).toByte() }
        store(legacy, KEY, payload)
        store(primary, KEY, payload.copyOf(1_000), expectedLength = payload.size.toLong())
        assertEquals(legacy.getContentMetadata(KEY), primary.getContentMetadata(KEY))
        val playing = primary.startReadWrite(KEY, 1_000L, payload.size - 1_000L)

        assertEquals(0, migrateRetainedMediaCacheResources(primary, legacy).copiedResources)
        assertEquals("playback is filling this one", 1_000L, primary.cacheSpace)

        primary.releaseHoleSpan(playing)
        migrateRetainedMediaCacheResources(primary, legacy, canImportResource = { it <= 100_000L })
        assertEquals("the whole song would not fit, so the start stays", 1_000L, primary.cacheSpace)

        assertEquals(1, migrateRetainedMediaCacheResources(primary, legacy).copiedResources)
        assertArrayEquals(payload, bytes(primary, KEY))
        assertTrue(legacy.keys.isEmpty())
    }

    @Test
    fun aSongBeingFilledAfterASeekKeepsWhatItAlreadyHas() = withCaches { primary, legacy ->
        val payload = ByteArray(200_000) { (it % 113).toByte() }
        store(legacy, KEY, payload)
        store(primary, KEY, payload.copyOf(1_000), expectedLength = payload.size.toLong())
        val afterSeek = primary.startReadWrite(KEY, 50_000L, payload.size - 50_000L)
        val file = primary.startFile(KEY, 50_000L, 1_000L)
        file.writeBytes(payload.copyOfRange(50_000, 51_000))
        primary.commitFile(file, 1_000L)
        primary.releaseHoleSpan(afterSeek)
        val playing = primary.startReadWrite(KEY, 51_000L, payload.size - 51_000L)

        try {
            assertEquals(0, migrateRetainedMediaCacheResources(primary, legacy).copiedResources)
            assertEquals(2_000L, primary.cacheSpace)
            assertEquals(payload.size.toLong(), legacy.cacheSpace)
        } finally {
            primary.releaseHoleSpan(playing)
        }
    }

    @Test
    fun importsNeverPushOutWhatIsAlreadyInUse() {
        assertTrue(fitsWithoutEviction(limit = 100L, used = 40L, length = 60L))
        assertFalse(fitsWithoutEviction(limit = 100L, used = 41L, length = 60L))
        assertFalse(fitsWithoutEviction(limit = 0L, used = 0L, length = 1L))
        assertTrue(fitsWithoutEviction(CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES, used = 1L shl 40, length = 1L shl 30))
    }

    @Test
    fun incompleteOrUnidentifiedResourcesRemainOnlyInTheRetainedStore() = withCaches { primary, legacy ->
        store(legacy, KEY, byteArrayOf(1, 2), expectedLength = 20L)
        store(legacy, "unknown", byteArrayOf(3, 4), identified = false)

        val result = migrateRetainedMediaCacheResources(primary, legacy)

        assertEquals(0, result.copiedResources)
        assertEquals(2, result.skippedResources)
        assertTrue(primary.keys.isEmpty())
        assertEquals(4L, legacy.cacheSpace)
    }

    @Test
    fun completeNeteaseResourceWithoutRepresentationIdMigratesAsOneStableKey() = withCaches { primary, legacy ->
        val payload = byteArrayOf(1, 3, 5, 7)
        store(legacy, KEY, payload)
        legacy.writeCachedPlaybackDescriptor(KEY, descriptor(payload.size.toLong(), null))
        val metadata = legacy.getContentMetadata(KEY)

        val result = migrateRetainedMediaCacheResources(primary, legacy)

        assertEquals(1, result.copiedResources)
        assertArrayEquals(payload, bytes(primary, KEY))
        assertEquals(metadata, primary.getContentMetadata(KEY))
        assertTrue(legacy.keys.isEmpty())
    }

    @Test
    fun previouslyUnsafeResourceIsNotPromotedToPersistentPlayback() = withCaches { primary, legacy ->
        store(legacy, KEY, byteArrayOf(1, 2))
        legacy.applyContentMetadataMutations(KEY, ContentMetadataMutations().set(CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY, "1"))

        val result = migrateRetainedMediaCacheResources(primary, legacy)

        assertEquals(0, result.copiedResources)
        assertTrue(primary.keys.isEmpty())
        assertEquals(2L, legacy.cacheSpace)
    }

    @Test
    fun activePlaybackWriterKeepsItsReservationWithoutMigrationBlocking() = withCaches { primary, legacy ->
        store(legacy, KEY, byteArrayOf(1, 2))
        val reserved = primary.startReadWrite(KEY, 0L, 2L)
        try {
            val result = migrateRetainedMediaCacheResources(primary, legacy)

            assertEquals(0, result.copiedResources)
            assertTrue(primary.getCachedSpans(KEY).isEmpty())
            assertEquals(2L, legacy.cacheSpace)
        } finally {
            primary.releaseHoleSpan(reserved)
        }
    }

    @Test
    fun cancelledMigrationKeepsSourceAndAllowsACompleteRetry() = withCaches { primary, legacy ->
        val payload = ByteArray(200_000) { (it % 113).toByte() }
        store(legacy, KEY, payload)

        val failure = runCatching {
            migrateRetainedMediaCacheResources(primary, legacy) { KEY !in primary.keys }
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertTrue(primary.getCachedSpans(KEY).isEmpty())
        assertArrayEquals(payload, bytes(legacy, KEY))
        val result = migrateRetainedMediaCacheResources(primary, legacy)
        assertEquals(1, result.copiedResources)
        assertArrayEquals(payload, bytes(primary, KEY))
    }

    @Test
    fun changedPrimaryIdentityDuringMigrationDoesNotPublishOldAudio() = withCaches { primary, legacy ->
        store(legacy, KEY, ByteArray(200_000) { 1 })
        val replacement = descriptor(200_000L, "different-remote-object")
        var changed = false

        val result = migrateRetainedMediaCacheResources(primary, legacy) {
            if (!changed && primary.readCachedPlaybackDescriptor(KEY) != null) {
                primary.writeCachedPlaybackDescriptor(KEY, replacement)
                changed = true
            }
            true
        }

        assertTrue(changed)
        assertEquals(0, result.copiedResources)
        assertTrue(primary.getCachedSpans(KEY).isEmpty())
        assertEquals(replacement, primary.readCachedPlaybackDescriptor(KEY))
        assertFalse(legacy.getCachedSpans(KEY).isEmpty())
    }

    @Test
    fun activeRecoveryStoreIsNeverImportedIntoItself() = withCaches { primary, _ ->
        store(primary, KEY, byteArrayOf(1, 2))

        val result = migrateRetainedMediaCacheResources(primary, primary)

        assertEquals(0, result.copiedResources)
        assertEquals(0, result.skippedResources)
        assertArrayEquals(byteArrayOf(1, 2), bytes(primary, KEY))
    }

    private fun withCaches(block: suspend (SimpleCache, SimpleCache) -> Unit) = runBlocking {
        val provider = provider()
        val primary = SimpleCache(temporary.newFolder(), NoOpCacheEvictor(), provider)
        val legacy = SimpleCache(temporary.newFolder(), NoOpCacheEvictor(), provider)
        try {
            primary.checkInitialization()
            legacy.checkInitialization()
            block(primary, legacy)
        } finally {
            legacy.release()
            primary.release()
            provider.close()
        }
    }

    private fun provider() = StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext<Context>())

    private fun store(
        cache: SimpleCache,
        key: String,
        payload: ByteArray,
        expectedLength: Long = payload.size.toLong(),
        identified: Boolean = true,
        quality: String = "lossless"
    ) {
        cache.applyContentMetadataMutations(key, ContentMetadataMutations().set(ContentMetadata.KEY_CONTENT_LENGTH, expectedLength))
        if (identified) cache.writeCachedPlaybackDescriptor(key, descriptor(expectedLength, quality = quality))
        val hole = cache.startReadWrite(key, 0L, expectedLength)
        try {
            val file = cache.startFile(key, 0L, payload.size.toLong())
            file.writeBytes(payload)
            cache.commitFile(file, payload.size.toLong())
        } finally {
            cache.releaseHoleSpan(hole)
        }
    }

    private fun descriptor(
        length: Long,
        identity: String? = "remote-object",
        quality: String = "lossless"
    ) = cachedPlaybackDescriptorFromAudioInfo(
        audioInfo = PlaybackAudioInfo(PlaybackAudioSource.NETEASE, qualityKey = quality, mimeType = "audio/flac"),
        expectedContentLength = length,
        representationIdentity = identity
    )

    private fun bytes(cache: SimpleCache, key: String): ByteArray = cache.getCachedSpans(key)
        .fold(ByteArray(0)) { bytes, span -> bytes + requireNotNull(span.file).readBytes() }

    private companion object {
        const val KEY = "netease-12-lossless"
    }
}
