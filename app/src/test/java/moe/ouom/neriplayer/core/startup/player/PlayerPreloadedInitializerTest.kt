package moe.ouom.neriplayer.core.startup.player

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStateSnapshot
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStatePreload
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.coroutineContext

class PlayerPreloadedInitializerTest {

    @Test
    fun `preferences and restored state are read on the io dispatcher before main thread init`() = runTest {
        val app = mock(Application::class.java)
        val ioDispatcher = StandardTestDispatcher(testScheduler, name = "io")
        val preferences = PlaybackPreferenceSnapshot(
            keepLastPlaybackProgress = false,
            keepPlaybackModeState = true
        )
        val restored = RestoredPlayerStatePreload.Completed(restoredSnapshot())
        val events = mutableListOf<String>()
        var initializedWith: Triple<Application, PlaybackPreferenceSnapshot, RestoredPlayerStatePreload>? = null
        val initializer = PlayerPreloadedInitializer(
            app = app,
            playerReady = { false },
            ioDispatcher = ioDispatcher,
            readPreferences = { application ->
                assertSame(app, application)
                events += "read@${currentDispatcherName(ioDispatcher)}"
                preferences
            },
            preloadState = { _, readPreferences ->
                events += "preload@${currentDispatcherName(ioDispatcher)}:" +
                    "${readPreferences.keepLastPlaybackProgress}/${readPreferences.keepPlaybackModeState}"
                restored
            },
            initializePlayer = { application, readPreferences, restoredState ->
                events += "init"
                initializedWith = Triple(application, readPreferences, restoredState)
            }
        )

        val result = initializer.initialize(beforeInitialize = { events += "frame" })

        assertSame(preferences, result)
        assertEquals(
            listOf("read@io", "preload@io:false/true", "frame", "init"),
            events
        )
        assertSame(app, initializedWith?.first)
        assertSame(preferences, initializedWith?.second)
        assertSame(restored, initializedWith?.third)
    }

    @Test
    fun `completed empty restoration still initializes the player`() = runTest {
        val app = mock(Application::class.java)
        val completedEmpty = RestoredPlayerStatePreload.Completed(null)
        var initializedState: RestoredPlayerStatePreload? = null
        var initCalls = 0
        val initializer = PlayerPreloadedInitializer(
            app = app,
            playerReady = { false },
            ioDispatcher = StandardTestDispatcher(testScheduler),
            readPreferences = { PlaybackPreferenceSnapshot() },
            preloadState = { _, _ -> completedEmpty },
            initializePlayer = { _, _, restoredState ->
                initCalls += 1
                initializedState = restoredState
            }
        )

        initializer.initialize()

        assertEquals(1, initCalls)
        assertSame(completedEmpty, initializedState)
    }

    @Test
    fun `failed preload result reaches runtime without changing its fallback meaning`() = runTest {
        val app = mock(Application::class.java)
        var initializedState: RestoredPlayerStatePreload? = null
        val initializer = PlayerPreloadedInitializer(
            app = app,
            playerReady = { false },
            ioDispatcher = StandardTestDispatcher(testScheduler),
            readPreferences = { PlaybackPreferenceSnapshot() },
            preloadState = { _, _ -> RestoredPlayerStatePreload.NeedsFallback },
            initializePlayer = { _, _, restoredState -> initializedState = restoredState }
        )

        initializer.initialize()

        assertSame(RestoredPlayerStatePreload.NeedsFallback, initializedState)
    }

    @Test
    fun `a running player is not asked to read its queue again`() = runTest {
        val app = mock(Application::class.java)
        var preloads = 0
        var initializedState: RestoredPlayerStatePreload? = null
        val initializer = PlayerPreloadedInitializer(
            app = app,
            playerReady = { true },
            ioDispatcher = StandardTestDispatcher(testScheduler),
            readPreferences = { PlaybackPreferenceSnapshot() },
            preloadState = { _, _ ->
                preloads += 1
                RestoredPlayerStatePreload.Completed(null)
            },
            initializePlayer = { _, _, restoredState -> initializedState = restoredState }
        )

        initializer.initialize()

        assertEquals(0, preloads)
        assertSame(RestoredPlayerStatePreload.NeedsFallback, initializedState)
    }

    @Test
    fun `a player released while waiting for the frame gets its queue read off the main thread`() = runTest {
        val app = mock(Application::class.java)
        val ioDispatcher = StandardTestDispatcher(testScheduler, name = "io")
        val restored = RestoredPlayerStatePreload.Completed(restoredSnapshot())
        val events = mutableListOf<String>()
        var running = true
        var initializedState: RestoredPlayerStatePreload? = null
        val initializer = PlayerPreloadedInitializer(
            app = app,
            playerReady = { running },
            ioDispatcher = ioDispatcher,
            readPreferences = { PlaybackPreferenceSnapshot() },
            preloadState = { _, _ ->
                events += "preload@${currentDispatcherName(ioDispatcher)}"
                restored
            },
            initializePlayer = { _, _, restoredState ->
                events += "init"
                initializedState = restoredState
            }
        )

        initializer.initialize(beforeInitialize = {
            events += "frame"
            running = false
        })

        assertEquals(listOf("frame", "preload@io", "init"), events)
        assertSame(restored, initializedState)
    }

    @Test
    fun `cancelled preload does not advance to the ui frame or initialize runtime`() = runTest {
        val app = mock(Application::class.java)
        val cancellation = CancellationException("cancel fixture")
        val events = mutableListOf<String>()
        val initializer = PlayerPreloadedInitializer(
            app = app,
            playerReady = { false },
            ioDispatcher = StandardTestDispatcher(testScheduler),
            readPreferences = { PlaybackPreferenceSnapshot() },
            preloadState = { _, _ -> throw cancellation },
            initializePlayer = { _, _, _ -> events += "init" }
        )

        val thrown = runCatching { initializer.initialize(beforeInitialize = { events += "frame" }) }.exceptionOrNull()

        assertEquals(cancellation.javaClass, thrown?.javaClass)
        assertEquals(cancellation.message, thrown?.message)
        assertTrue(generateSequence(thrown) { it.cause }.any { it === cancellation })
        assertEquals(emptyList<String>(), events)
    }

    private suspend fun currentDispatcherName(ioDispatcher: CoroutineDispatcher): String {
        return if (coroutineContext[ContinuationInterceptor] === ioDispatcher) "io" else "other"
    }

    private fun restoredSnapshot() = RestoredPlayerStateSnapshot(
        playlist = emptyList(),
        currentIndex = 0,
        currentMediaUrl = null,
        repeatMode = 0,
        shuffleEnabled = false,
        shuffleRestorePlaylist = null,
        shuffleRestoreIndex = -1,
        resumePositionMs = 0L,
        shouldResumePlayback = false,
        originalPlaylistSize = 0,
        persistedIndex = 0
    )
}
