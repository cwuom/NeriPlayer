package moe.ouom.neriplayer.core.di

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.network.weblogin.ForegroundWebLoginGuard
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AppContainerBootstrapTest {

    @Test
    fun `resolveInitialBypassProxy prefers persisted setting`() {
        val resolved = resolveInitialBypassProxy(currentValue = true) { false }

        assertFalse(resolved)
    }

    @Test
    fun `resolveInitialBypassProxy falls back to current value when loading fails`() {
        val resolved = resolveInitialBypassProxy(currentValue = true) {
            error("boom")
        }

        assertTrue(resolved)
    }

    @Test
    fun `resolveInitialManagedDownloadSettings prefers persisted values`() {
        val resolved = resolveInitialManagedDownloadSettings(
            loadDirectoryUri = { "content://downloads/tree/neri" },
            loadDirectoryLabel = { "SD Card" },
            loadFileNameTemplate = { "%title%" }
        )

        assertEquals("content://downloads/tree/neri", resolved.directoryUri)
        assertEquals("SD Card", resolved.directoryLabel)
        assertEquals("%title%", resolved.fileNameTemplate)
    }

    @Test
    fun `resolveInitialManagedDownloadSettings normalizes blanks to null`() {
        val resolved = resolveInitialManagedDownloadSettings(
            loadDirectoryUri = { " " },
            loadDirectoryLabel = { "" },
            loadFileNameTemplate = { " " }
        )

        assertNull(resolved.directoryUri)
        assertNull(resolved.directoryLabel)
        assertNull(resolved.fileNameTemplate)
    }

    @Test
    fun `resolveInitialManagedDownloadSettings falls back to current values when loading fails`() {
        val resolved = resolveInitialManagedDownloadSettings(
            currentDirectoryUri = "content://downloads/tree/current",
            currentDirectoryLabel = "Current",
            currentFileNameTemplate = "%artist%",
            loadDirectoryUri = { error("boom-uri") },
            loadDirectoryLabel = { error("boom-label") },
            loadFileNameTemplate = { error("boom-template") }
        )

        assertEquals("content://downloads/tree/current", resolved.directoryUri)
        assertEquals("Current", resolved.directoryLabel)
        assertEquals("%artist%", resolved.fileNameTemplate)
    }

    @Test
    fun `resolveInitialManagedDownloadSettings preserves healthy field when sibling load fails`() {
        val resolved = resolveInitialManagedDownloadSettings(
            currentDirectoryUri = "content://downloads/tree/current",
            currentDirectoryLabel = "Current",
            currentFileNameTemplate = "%artist%",
            loadDirectoryUri = { error("boom-uri") },
            loadDirectoryLabel = { "USB Music" },
            loadFileNameTemplate = { "%album% - %title%" }
        )

        assertEquals("content://downloads/tree/current", resolved.directoryUri)
        assertEquals("USB Music", resolved.directoryLabel)
        assertEquals("%album% - %title%", resolved.fileNameTemplate)
    }

    @Test
    fun `handleYouTubeAuthStateChanged clears caches without canceling in-flight playback`() {
        val steps = mutableListOf<String>()
        var cancelInFlightPlayableAudio: Boolean? = null

        handleYouTubeAuthStateChanged(
            bundle = YouTubeAuthBundle(cookies = mapOf("SAPISID" to "cookie")),
            clearBootstrapCache = { steps += "client" },
            clearPlaybackAuthBoundCaches = { cancelInFlight ->
                cancelInFlightPlayableAudio = cancelInFlight
                steps += "playback"
            },
            evictConnections = { steps += "connections" },
            warmBootstrapAsync = { steps += "warm" }
        )

        assertEquals(listOf("client", "playback", "connections", "warm"), steps)
        assertFalse(cancelInFlightPlayableAudio ?: true)
    }

    @Test
    fun `handleYouTubeAuthStateChanged rewarms after losing login cookies`() {
        var warmCalls = 0

        handleYouTubeAuthStateChanged(
            bundle = YouTubeAuthBundle(),
            clearBootstrapCache = {},
            clearPlaybackAuthBoundCaches = {},
            evictConnections = {},
            warmBootstrapAsync = { warmCalls += 1 }
        )

        // 退登刚把缓存全清掉, 这时更不能不预热, 否则下一次播放要从零重来
        assertEquals(1, warmCalls)
    }

    @Test
    fun `warmYouTubePlaybackIfEnabled triggers warm bootstrap`() {
        var warmCalls = 0

        warmYouTubePlaybackIfEnabled(warmBootstrapAsync = { warmCalls += 1 })

        assertEquals(1, warmCalls)
    }

    @Test
    fun `warmYouTubePlaybackIfEnabled still warms an anonymous session`() {
        var warmCalls = 0

        // 匿名播放照样要付 bootstrap 和 player.js, 卡在登录判断上等于让最需要预热的那批人裸奔
        warmYouTubePlaybackIfEnabled(warmBootstrapAsync = { warmCalls += 1 })

        assertEquals(1, warmCalls)
    }

    @Test
    fun `warmYouTubePlaybackIfEnabled skips warm bootstrap when YouTube is disabled`() {
        var warmCalls = 0

        warmYouTubePlaybackIfEnabled(
            youtubeEnabled = false,
            warmBootstrapAsync = { warmCalls += 1 }
        )

        assertEquals(0, warmCalls)
    }

    @Test
    fun `warmYouTubePlaybackIfEnabled skips background warm bootstrap when runtime disables it`() {
        var warmCalls = 0

        warmYouTubePlaybackIfEnabled(
            backgroundWarmupAllowed = false,
            warmBootstrapAsync = { warmCalls += 1 }
        )

        assertEquals(0, warmCalls)
    }

    @Test
    fun `handleYouTubeAuthStateChanged does nothing when YouTube is disabled`() {
        val steps = mutableListOf<String>()

        handleYouTubeAuthStateChanged(
            bundle = YouTubeAuthBundle(cookies = mapOf("SAPISID" to "cookie")),
            clearBootstrapCache = { steps += "client" },
            clearPlaybackAuthBoundCaches = { steps += "playback" },
            evictConnections = { steps += "connections" },
            youtubeEnabled = false,
            warmBootstrapAsync = { steps += "warm" }
        )

        assertTrue(steps.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `nothing connects before the privacy notice and the setup are done`() = runTest {
        val accepted = MutableStateFlow<Boolean?>(null)
        val completed = MutableStateFlow<Boolean?>(null)
        val setup = async(start = CoroutineStart.UNDISPATCHED) { awaitStartupSetup(accepted, completed) }

        for ((acceptedNow, completedNow) in listOf(false to false, false to true, null to true, true to false)) {
            accepted.value = acceptedNow
            completed.value = completedNow
            runCurrent()
            assertFalse("accepted=$acceptedNow completed=$completedNow", setup.isCompleted)
        }

        completed.value = true
        runCurrent()
        assertTrue(setup.isCompleted)
    }

    @Test
    fun `startup guard skips repository construction during foreground login`() {
        withStartupYouTubeFeature(enabled = true) {
            val probe = GuardOnlyWarmupProbe()

            ForegroundWebLoginGuard.enter("startup-guard-only-test").use {
                AppContainer.warmYouTubePlaybackOnAppStart(
                    backgroundWarmupAllowed = { true },
                    loadWarmBootstrap = probe::loadWarmBootstrap
                )
            }

            assertFalse(probe.repository.isInitialized())
            assertEquals(0, probe.warmCalls)
        }
    }

    @Test
    fun `startup guard skips repository construction when runtime blocks background warmup`() {
        withStartupYouTubeFeature(enabled = true) {
            val probe = GuardOnlyWarmupProbe()

            AppContainer.warmYouTubePlaybackOnAppStart(
                backgroundWarmupAllowed = { false },
                loadWarmBootstrap = probe::loadWarmBootstrap
            )

            assertFalse(probe.repository.isInitialized())
            assertEquals(0, probe.warmCalls)
        }
    }

    @Test
    fun `disabled startup guard never constructs the repository`() {
        withStartupYouTubeFeature(enabled = false) {
            val probe = GuardOnlyWarmupProbe()

            AppContainer.warmYouTubePlaybackOnAppStart(
                backgroundWarmupAllowed = { error("runtime must remain lazy when disabled") },
                loadWarmBootstrap = probe::loadWarmBootstrap
            )

            assertFalse(probe.repository.isInitialized())
            assertEquals(0, probe.warmCalls)
        }
    }

    @Test
    fun `allowed anonymous startup warmup constructs and warms once on the caller thread`() {
        withStartupYouTubeFeature(enabled = true) {
            val probe = GuardOnlyWarmupProbe()
            val callerThread = Thread.currentThread()

            AppContainer.warmYouTubePlaybackOnAppStart(
                backgroundWarmupAllowed = { true },
                loadWarmBootstrap = probe::loadWarmBootstrap
            )

            assertTrue(probe.repository.isInitialized())
            assertEquals(1, probe.constructionCalls)
            assertEquals(1, probe.warmCalls)
            assertSame(callerThread, probe.constructionThread)
            assertSame(callerThread, probe.warmThread)
        }
    }

    @Test
    fun `allowed startup constructor failure still reaches the caller synchronously`() {
        withStartupYouTubeFeature(enabled = true) {
            val failure = IllegalStateException("synthetic repository constructor failure")

            val thrown = runCatching {
                AppContainer.warmYouTubePlaybackOnAppStart(
                    backgroundWarmupAllowed = { true },
                    loadWarmBootstrap = { throw failure }
                )
            }.exceptionOrNull()

            assertSame(failure, thrown)
        }
    }

    private inline fun withStartupYouTubeFeature(enabled: Boolean, block: () -> Unit) {
        val previous = YouTubeFeatureGate.isEnabled()
        YouTubeFeatureGate.update(enabled)
        try {
            block()
        } finally {
            YouTubeFeatureGate.update(previous)
        }
    }

    private class GuardOnlyWarmupProbe {
        var constructionCalls = 0
        var warmCalls = 0
        var constructionThread: Thread? = null
        var warmThread: Thread? = null
        val repository = lazy {
            constructionCalls += 1
            constructionThread = Thread.currentThread()
            GuardOnlyWarmRepository {
                warmCalls += 1
                warmThread = Thread.currentThread()
            }
        }

        fun loadWarmBootstrap(): () -> Unit = repository.value::warmBootstrapAsync
    }

    private class GuardOnlyWarmRepository(private val onWarm: () -> Unit) {
        fun warmBootstrapAsync() {
            onWarm()
        }
    }
}
