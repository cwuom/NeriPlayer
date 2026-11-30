@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import android.app.Application
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.storage.source.PlaybackMediaCacheStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StoredAudioCachesTest {
    @Test
    fun `explicit audio cleanup reaches persistent legacy and recovery stores`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val storage = PlaybackMediaCacheStorage(context.filesDir, context.cacheDir)
        val directories = listOf(storage.primaryDirectory, storage.legacyDirectory,
            File(storage.retainedLegacyRoot, "archived"), storage.recoveryDirectory)
        val provider = StandaloneDatabaseProvider(context)
        for (directory in directories) {
            val cache = SimpleCache(directory, NoOpCacheEvictor(), provider)
            try {
                val hole = cache.startReadWrite("track", 0L, 4L)
                try {
                    val span = cache.startFile("track", 0L, 4L)
                    span.writeBytes(byteArrayOf(1, 2, 3, 4))
                    cache.commitFile(span, 4L)
                } finally {
                    cache.releaseHoleSpan(hole)
                }
            } finally {
                cache.release()
            }
        }
        val active = SimpleCache(storage.primaryDirectory, NoOpCacheEvictor(), provider)
        try {
            var bytes = 0L
            val complete = withStoredAudioCaches(context, active, storage.primaryDirectory) { cache ->
                bytes += cache.cacheSpace
                cache.keys.toList().forEach(cache::removeResource)
            }
            assertTrue(complete)
            assertEquals(16L, bytes)
            assertEquals(0L, active.cacheSpace)
            assertTrue(withStoredAudioCaches(context, active, storage.primaryDirectory) { cache ->
                assertEquals(0L, cache.cacheSpace)
            })
        } finally {
            active.release()
            provider.close()
        }
    }

    @Test
    fun `unknown retained identity stays untouched and reports incomplete cleanup`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val storage = PlaybackMediaCacheStorage(context.filesDir, context.cacheDir)
        val unknown = File(storage.retainedLegacyRoot, "unknown").apply { mkdirs() }
        val audio = File(unknown, "1.0.0.v3.exo").apply { writeText("preserve me") }

        assertFalse(withStoredAudioCaches(context, null, null) { cache ->
            cache.keys.toList().forEach(cache::removeResource)
        })
        assertEquals("preserve me", audio.readText())
    }

    @Test
    fun `cleanup never follows a symlink at the retained root`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val storage = PlaybackMediaCacheStorage(context.filesDir, context.cacheDir)
        val external = File(context.filesDir, "unrelated/archive").apply { mkdirs() }
        val provider = StandaloneDatabaseProvider(context)
        val cache = SimpleCache(external, NoOpCacheEvictor(), provider)
        val audio: File
        try {
            val hole = cache.startReadWrite("track", 0L, 4L)
            try {
                audio = cache.startFile("track", 0L, 4L)
                audio.writeBytes(byteArrayOf(1, 2, 3, 4))
                cache.commitFile(audio, 4L)
            } finally {
                cache.releaseHoleSpan(hole)
            }
        } finally {
            cache.release()
            provider.close()
        }
        Files.createSymbolicLink(
            storage.retainedLegacyRoot.toPath(),
            requireNotNull(external.parentFile).toPath()
        )

        assertFalse(withStoredAudioCaches(context, null, null) { stored ->
            stored.keys.toList().forEach(stored::removeResource)
        })
        assertTrue(audio.isFile)
        assertEquals(4L, audio.length())
    }
}
