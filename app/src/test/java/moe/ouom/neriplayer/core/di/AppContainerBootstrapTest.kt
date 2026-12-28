package moe.ouom.neriplayer.core.di

import kotlinx.coroutines.flow.flowOf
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
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class AppContainerBootstrapTest {

    @Test
    fun `first empty cookie emission can race client construction`() {
        checkFirstCookieEmission(emptyMap())
    }

    @Test
    fun `first signed in emission applies the current cookies under lock`() {
        checkFirstCookieEmission(mapOf("MUSIC_U" to "account"))
    }

    @Test
    fun `logout during first client construction invalidates the pending emission`() {
        checkFirstCookieEmission(mapOf("MUSIC_U" to "account"), logout = true)
    }

    private fun checkFirstCookieEmission(emitted: Map<String, String>, logout: Boolean = false) {
        val mutationLock = ReentrantLock()
        var current = emitted
        val firstAccess = CyclicBarrier(2)
        val client = lazy {
            // 构造线程已持有 lazy 锁，等观察器也要取客户端时再读账号
            firstAccess.await(5, TimeUnit.SECONDS)
            if (!mutationLock.tryLock(2, TimeUnit.SECONDS)) return@lazy null
            try {
                if (logout) current = emptyMap()
                current
            } finally {
                mutationLock.unlock()
            }
        }
        val favorites = Any()
        val applied = mutableListOf<Map<String, String>>()
        val workers = Executors.newFixedThreadPool(2)
        try {
            val construction = workers.submit<Map<String, String>?> { client.value }
            val observation = workers.submit<Unit> {
                applyObservedNeteaseCookies(
                    cookies = emitted,
                    getClient = {
                        firstAccess.await(5, TimeUnit.SECONDS)
                        client.value
                    },
                    getFavoriteSync = {
                        assertFalse(mutationLock.isHeldByCurrentThread)
                        favorites
                    },
                    withCurrentCookiesIfMatches = { expected, action ->
                        mutationLock.withLock {
                            if (expected != current) return@withLock false
                            action(current)
                            true
                        }
                    }
                ) { initialCookies, sync, cookies ->
                    assertTrue(mutationLock.isHeldByCurrentThread)
                    assertSame(current, initialCookies)
                    assertSame(favorites, sync)
                    applied += cookies
                }
            }
            val expected = if (logout) emptyMap<String, String>() else emitted
            assertEquals("client could not read the current account", expected, construction.get(10, TimeUnit.SECONDS))
            observation.get(10, TimeUnit.SECONDS)
            if (logout) assertTrue(applied.isEmpty()) else assertEquals(listOf(emitted), applied)
        } finally {
            workers.shutdownNow()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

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

    @Test
    fun `a saved choice that turns YouTube off wins over an outdated startup mirror`() = runTest {
        var warmCalls = 0

        warmIfStillEnabled(savedEnabled = flowOf(false)) { warmCalls += 1 }
        assertEquals(0, warmCalls)

        warmIfStillEnabled(savedEnabled = flowOf(true)) { warmCalls += 1 }
        assertEquals(1, warmCalls)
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
