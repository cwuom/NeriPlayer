package moe.ouom.neriplayer.core.player.lifecycle.runtime

import android.app.Application
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.lifecycle.PlaybackMediaCacheOwner
import moe.ouom.neriplayer.data.local.storage.source.PlaybackMediaCacheStorage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class PlayerEngineHandlesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob())
    private val engine = PlayerEngineHandles(mediaCacheMigrationScope = { scope })

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `unattached application and player keep lateinit semantics`() {
        assertFalse(engine.isApplicationInitialized())
        assertFalse(engine.isPlayerInitialized())
        assertThrows(UninitializedPropertyAccessException::class.java) { engine.application }
        assertThrows(UninitializedPropertyAccessException::class.java) { engine.player }

        val app = mock(Application::class.java)
        val player = mock(ExoPlayer::class.java)
        engine.attachApplication(app)
        engine.attachPlayer(player)

        assertSame(app, engine.application)
        assertSame(player, engine.player)
        assertTrue(engine.isApplicationInitialized())
        assertTrue(engine.isPlayerInitialized())
    }

    @Test
    fun `binding keeps the first application while initialize replaces it`() {
        val first = mock(Application::class.java)
        val second = mock(Application::class.java)

        engine.bindApplication(first)
        engine.bindApplication(second)
        assertSame("bindApplication must not replace an already bound application", first, engine.application)

        engine.attachApplication(second)
        assertSame(second, engine.application)
    }

    @Test
    fun `initialization admission rejects concurrent and repeated attempts`() {
        assertTrue(engine.beginInitialization())
        assertTrue(engine.initializationInProgress)
        assertFalse("a running initialization must reject a second attempt", engine.beginInitialization())

        engine.endInitializationAttempt()
        assertFalse(engine.initializationInProgress)
        assertTrue(engine.beginInitialization())

        engine.markInitialized()
        engine.endInitializationAttempt()
        assertTrue(engine.initialized)
        assertFalse("an initialized engine must reject initialize", engine.beginInitialization())
        assertFalse(engine.initializationInProgress)

        engine.markUninitialized()
        assertFalse(engine.initialized)
        assertTrue(engine.beginInitialization())
    }

    @Test
    fun `state files live under the files directory`() {
        val filesDir = File("files")

        engine.attachStateFiles(filesDir)

        assertEquals(File(filesDir, "last_playlist.json"), engine.stateFile)
        assertEquals(File(filesDir, "last_playback_state.json"), engine.playbackStateFile)
    }

    @Test
    fun `player release ignores an unattached player and stops before releasing`() {
        engine.stopAndReleasePlayer()
        engine.releasePlayerAfterFailedInitialization()

        val player = mock(ExoPlayer::class.java)
        doThrow(IllegalStateException("stop failed")).`when`(player).stop()
        engine.attachPlayer(player)
        engine.stopAndReleasePlayer()
        val order = inOrder(player)
        order.verify(player).stop()
        order.verify(player).release()

        val failed = mock(ExoPlayer::class.java)
        engine.attachPlayer(failed)
        engine.releasePlayerAfterFailedInitialization()
        verify(failed, never()).stop()
        verify(failed).release()
    }

    @Test
    fun `conditional factory is closed and detached as separate steps`() {
        val factory = mock(ConditionalHttpDataSourceFactory::class.java)
        engine.attachConditionalHttpFactory(factory)

        engine.closeConditionalHttpFactory()
        verify(factory).close()
        assertSame("closing must not drop the reference before the caller detaches it", factory, engine.conditionalHttpFactory)

        engine.detachConditionalHttpFactory()
        assertNull(engine.conditionalHttpFactory)
        engine.closeConditionalHttpFactory()
    }

    @Test
    fun `cache size updates reach the active media cache owner`() {
        val owner = mock(PlaybackMediaCacheOwner::class.java)
        engine.installForTest(playbackMediaCacheOwner = owner)

        engine.startWithCacheSize(0L)
        assertEquals(0L, engine.currentCacheSize)
        verify(owner, never()).updateMaxCacheSize(0L)

        engine.updateCacheSizeLimit(4096L)
        assertEquals(4096L, engine.currentCacheSize)
        verify(owner).updateMaxCacheSize(4096L)
    }

    @Test
    fun `pcm processing requirement reports only changes until reset`() {
        assertNull(engine.lastRequiresPcmAudioProcessing)
        assertTrue(engine.recordPcmAudioProcessingRequirement(true))
        assertFalse(engine.recordPcmAudioProcessingRequirement(true))
        assertTrue(engine.recordPcmAudioProcessingRequirement(false))
        assertEquals(false, engine.lastRequiresPcmAudioProcessing)

        engine.resetPcmAudioProcessingRequirement()
        assertNull(engine.lastRequiresPcmAudioProcessing)
        assertTrue(engine.recordPcmAudioProcessingRequirement(false))
    }

    @Test
    fun `audio focus handling reports only changes until another player is attached`() {
        assertTrue(engine.recordAudioFocusHandling(true))
        assertFalse(engine.recordAudioFocusHandling(true))
        assertTrue(engine.recordAudioFocusHandling(false))
        assertFalse(engine.recordAudioFocusHandling(false))

        engine.attachPlayer(mock(ExoPlayer::class.java))
        assertTrue(engine.recordAudioFocusHandling(false))
    }

    @Test
    fun `offload stall fallback and now playing visibility are recorded`() {
        assertFalse(engine.audioOffloadStallFallbackActive)
        engine.activateAudioOffloadStallFallback()
        assertTrue(engine.audioOffloadStallFallbackActive)

        engine.updateInteractiveNowPlayingVisible(true)
        assertTrue(engine.interactiveNowPlayingVisible)
        engine.updateInteractiveNowPlayingVisible(false)
        assertFalse(engine.interactiveNowPlayingVisible)
    }

    @Test
    fun `releasing a cache without owner clears the reference before releasing it`() {
        val cache = mock(Cache::class.java)
        doAnswer {
            assertFalse("the reference must be cleared before release", engine.isCacheInitialized())
            null
        }.`when`(cache).release()
        val migration = Job()
        engine.installForTest(cache = cache, mediaCacheMigrationJob = migration)

        engine.releaseMediaCache()

        verify(cache).release()
        assertFalse(engine.isCacheInitialized())
        assertTrue(migration.isCancelled)
        assertNull(engine.mediaCacheMigrationJob)
    }

    @Test
    fun `releasing an owned cache closes the owner instead of the cache`() {
        val cache = mock(Cache::class.java)
        val owner = mock(PlaybackMediaCacheOwner::class.java)
        engine.installForTest(cache = cache, playbackMediaCacheOwner = owner)

        engine.releaseMediaCache()

        verify(owner).close()
        verify(cache, never()).release()
        assertNull(engine.cache)
        assertNull(engine.playbackMediaCacheOwner)
    }

    @Test
    fun `cache readers without an owner get the published cache directly`() = runBlocking {
        val cache = mock(Cache::class.java)
        engine.installForTest(cache = cache)

        assertSame(cache, engine.awaitPlaybackMediaCache())
    }

    @Test
    fun `stopping migration cancels and forgets the job`() = runBlocking {
        val migration = Job()
        engine.installForTest(mediaCacheMigrationJob = migration)

        engine.stopMediaCacheMigration()

        assertTrue(migration.isCancelled)
        assertNull(engine.mediaCacheMigrationJob)
    }

    @Test
    fun `retained cache import needs an open writable cache and another stored directory`() {
        val storage = PlaybackMediaCacheStorage(temp.newFolder("files"), temp.newFolder("cache"))
        storage.primaryDirectory.mkdirs()
        val owner = mock(PlaybackMediaCacheOwner::class.java)
        `when`(owner.canWriteCache).thenReturn(true)
        `when`(owner.activeDirectory).thenReturn(storage.primaryDirectory)

        engine.migrateRetainedPlaybackCaches(owner, storage)
        assertNull("no cache is open yet", engine.mediaCacheMigrationJob)

        engine.installForTest(cache = mock(Cache::class.java))
        engine.migrateRetainedPlaybackCaches(owner, storage)
        assertNull("only the active directory exists", engine.mediaCacheMigrationJob)

        storage.legacyDirectory.mkdirs()
        `when`(owner.activeDirectory).thenReturn(null)
        engine.migrateRetainedPlaybackCaches(owner, storage)
        assertNull("the owner has no active directory", engine.mediaCacheMigrationJob)

        `when`(owner.activeDirectory).thenReturn(storage.primaryDirectory)
        `when`(owner.canWriteCache).thenReturn(false)
        engine.migrateRetainedPlaybackCaches(owner, storage)
        assertNull("caching is disabled", engine.mediaCacheMigrationJob)
    }

    @Test
    fun `a new retained cache import replaces the running one`() {
        val migrationScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher())
        val isolatedEngine = PlayerEngineHandles(mediaCacheMigrationScope = { migrationScope })
        val storage = PlaybackMediaCacheStorage(temp.newFolder("files"), temp.newFolder("cache"))
        storage.legacyDirectory.mkdirs()
        val owner = mock(PlaybackMediaCacheOwner::class.java)
        `when`(owner.canWriteCache).thenReturn(true)
        `when`(owner.activeDirectory).thenReturn(storage.primaryDirectory)
        val previous = Job()
        isolatedEngine.installForTest(cache = mock(Cache::class.java), mediaCacheMigrationJob = previous)

        try {
            isolatedEngine.migrateRetainedPlaybackCaches(owner, storage)

            assertTrue(previous.isCancelled)
            val started = isolatedEngine.mediaCacheMigrationJob
            assertNotSame(previous, started)
            assertEquals(true, started?.isActive)
        } finally {
            migrationScope.cancel()
        }
    }

    @Test
    fun `test hook restores unattached handles`() {
        val app = mock(Application::class.java)
        val player = mock(ExoPlayer::class.java)
        engine.installForTest(application = app, player = player, initialized = true)
        assertSame(app, engine.applicationForTest)
        assertSame(player, engine.playerForTest)

        engine.installForTest(application = null, player = null, initialized = false)

        assertNull(engine.applicationForTest)
        assertNull(engine.playerForTest)
        assertFalse(engine.isApplicationInitialized())
        assertFalse(engine.isPlayerInitialized())
        assertFalse(engine.initialized)
    }
}
