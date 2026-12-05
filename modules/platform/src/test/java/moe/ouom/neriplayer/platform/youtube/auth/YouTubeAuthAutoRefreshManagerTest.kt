package moe.ouom.neriplayer.platform.youtube.auth

import moe.ouom.neriplayer.platform.youtube.api.auth.normalized

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthHealth
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthState
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class YouTubeAuthAutoRefreshManagerTest {

    @Test
    fun `rotation completed after logout cannot publish cookies or report success`() = runBlocking {
        withRotationManager(replaceAuthDuringRotation = { YouTubeAuthBundle() }) { manager, saved, _ ->
            val result = manager.refreshIfNeeded(reason = "synthetic logout race", force = true)

            assertFalse(result.refreshed)
            assertFalse(result.authChanged)
            assertTrue(saved().cookies.isEmpty())
        }
    }

    @Test
    fun `rotation storage failure preserves the current account and lets the caller continue`() = runBlocking {
        assertStorageFailureIsReturned()
    }

    @Test
    fun `rotation completed after switching accounts cannot mix account cookies`() = runBlocking {
        withRotationManager(replaceAuthDuringRotation = {
            YouTubeAuthBundle(cookies = mapOf("__Secure-1PSID" to "new-session", "SAPISID" to "new-binding"))
        }) { manager, saved, _ ->
            val result = manager.refreshIfNeeded(reason = "synthetic account switch", force = true)

            assertFalse(result.refreshed)
            assertEquals("auth_changed", result.reason)
            assertEquals(mapOf("__Secure-1PSID" to "new-session", "SAPISID" to "new-binding"), saved().cookies)
        }
    }

    @Test
    fun `rotation from an earlier login is rejected even when the same cookies are saved again`() = runBlocking {
        withRotationManager(replaceAuthDuringRotation = { it }) { manager, saved, initial ->
            val result = manager.refreshIfNeeded(reason = "synthetic repeated login", force = true)

            assertFalse(result.refreshed)
            assertEquals("auth_changed", result.reason)
            assertEquals(initial, saved())
        }
    }

    @Test
    fun `rotation publishes changed cookies before reporting successful refresh`() = runBlocking {
        withRotationManager { manager, saved, _ ->
            val result = manager.refreshIfNeeded(reason = "synthetic rotation", force = true)

            assertTrue(result.attempted)
            assertTrue(result.refreshed)
            assertTrue(result.authChanged)
            assertEquals("rotated", result.reason)
            assertEquals("synthetic-rotated", saved().cookies["__Secure-1PSIDTS"])
        }
    }

    @Test
    fun `a healthy session still rotates on schedule without a forced refresh`() = runBlocking {
        val requests = mutableListOf<Request>()
        withRotationManager(rotationRequests = requests) { manager, saved, _ ->
            val result = manager.refreshIfNeeded(reason = "synthetic api call", force = false)

            assertEquals("rotated", result.reason)
            assertEquals("synthetic-rotated", saved().cookies["__Secure-1PSIDTS"])
            // youtube.com 的会话 cookie 只认自己账号域的轮换端点, 发到 accounts.google.com 一律 401
            assertEquals("https://accounts.youtube.com/RotateCookies", requests.single().url.toString())
            assertEquals("https://accounts.youtube.com", requests.single().header("Origin"))
        }
    }

    @Test
    fun `a healthy session between rotations skips the request and never opens a WebView`() = runBlocking {
        val requests = mutableListOf<Request>()
        withRotationManager(rotationRequests = requests) { manager, _, _ ->
            manager.refreshIfNeeded(reason = "synthetic first call", force = false)

            val result = manager.refreshIfNeeded(reason = "synthetic second call", force = false)

            assertEquals("auth_valid", result.reason)
            assertFalse(result.attempted)
            assertEquals(1, requests.size)
        }
    }

    @Test
    fun `rotation update programming errors are not treated as storage failures`() = runBlocking {
        assertUpdateFailureEscapes(IllegalStateException("synthetic update bug"))
    }

    @Test
    fun `rotation update cancellation is not treated as a storage failure`() = runBlocking {
        assertUpdateFailureEscapes(CancellationException("synthetic cancellation"))
    }

    private suspend fun assertStorageFailureIsReturned() {
        withRotationManager(
            updateFailure = IOException("synthetic storage failure")
        ) { manager, saved, initial ->
            val result = manager.refreshIfNeeded(reason = "synthetic rotation", force = true)

            assertTrue(result.attempted)
            assertFalse(result.refreshed)
            assertFalse(result.authChanged)
            assertEquals("storage_unavailable", result.reason)
            assertEquals(initial, saved())
        }
    }

    private suspend fun assertUpdateFailureEscapes(failure: RuntimeException) {
        withRotationManager(updateFailure = failure) { manager, saved, initial ->
            try {
                manager.refreshIfNeeded(reason = "synthetic rotation", force = true)
                fail("The update exception must propagate")
            } catch (actual: RuntimeException) {
                assertEquals(failure.javaClass, actual.javaClass)
                assertEquals(failure.message, actual.message)
                // 跨子协程边界时栈恢复会复制异常，但必须保留最初的失败
                assertTrue(generateSequence<Throwable>(actual) { it.cause }.any { it === failure })
            }
            assertEquals(initial, saved())
        }
    }

    private suspend fun withRotationManager(
        updateFailure: Exception? = null,
        replaceAuthDuringRotation: ((YouTubeAuthBundle) -> YouTubeAuthBundle)? = null,
        rotationRequests: MutableList<Request>? = null,
        block: suspend (YouTubeAuthAutoRefreshManager, () -> YouTubeAuthBundle, YouTubeAuthBundle) -> Unit
    ) {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val initial = YouTubeAuthBundle(
            cookies = mapOf("__Secure-1PSID" to "synthetic-session", "SAPISID" to "synthetic-binding"),
            savedAt = 1L
        ).normalized()
        val store = RefreshTestAuthStore(initial, updateFailure)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("/RotateCookies", chain.request().url.encodedPath)
            rotationRequests?.add(chain.request())
            replaceAuthDuringRotation?.let { replace -> store.replaceAuth(replace(store.captureAuthSnapshot().auth)) }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Set-Cookie", "__Secure-1PSIDTS=synthetic-rotated; Path=/; Secure; HttpOnly")
                .body("".toResponseBody())
                .build()
        }.build()
        val previouslyEnabled = YouTubeFeatureGate.isEnabled()
        YouTubeFeatureGate.update(true)
        try {
            val manager = YouTubeAuthAutoRefreshManager(
                context = context,
                httpClientProvider = { client },
                authStore = store,
                awaitWebViewRoute = { true }
            )
            block(manager, { store.captureAuthSnapshot().auth }, initial)
        } finally {
            YouTubeFeatureGate.update(previouslyEnabled)
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun shouldAcceptYouTubeRefreshResult_rejectsSettledGuestPage() {
        assertFalse(
            shouldAcceptYouTubeRefreshResult(
                pageReady = true,
                hasYtcfg = true,
                hasLiveSessionSignal = false,
                recoveredActiveSession = false
            )
        )
    }

    @Test
    fun shouldAcceptYouTubeRefreshResult_acceptsRecoveredAuthOnSettledPage() {
        assertTrue(
            shouldAcceptYouTubeRefreshResult(
                pageReady = true,
                hasYtcfg = true,
                hasLiveSessionSignal = false,
                recoveredActiveSession = true
            )
        )
    }

    @Test
    fun shouldAcceptYouTubeRefreshResult_rejectsSettledGuestPageWhenOnlyCookiesChanged() {
        assertFalse(
            shouldAcceptYouTubeRefreshResult(
                pageReady = true,
                hasYtcfg = true,
                hasLiveSessionSignal = false,
                recoveredActiveSession = false
            )
        )
    }

    @Test
    fun shouldAcceptYouTubeRefreshResult_acceptsLiveSessionSignal() {
        assertTrue(
            shouldAcceptYouTubeRefreshResult(
                pageReady = true,
                hasYtcfg = true,
                hasLiveSessionSignal = true,
                recoveredActiveSession = false
            )
        )
    }

    @Test
    fun shouldAcceptYouTubeRefreshResult_rejectsCookieChurnBeforePageSettles() {
        assertFalse(
            shouldAcceptYouTubeRefreshResult(
                pageReady = false,
                hasYtcfg = false,
                hasLiveSessionSignal = false,
                recoveredActiveSession = false
            )
        )
    }

    @Test
    fun shouldAcceptYouTubeRefreshResult_allowsActiveSessionRecoveryBeforePageSettles() {
        assertTrue(
            shouldAcceptYouTubeRefreshResult(
                pageReady = false,
                hasYtcfg = false,
                hasLiveSessionSignal = false,
                recoveredActiveSession = true
            )
        )
    }

    @Test
    fun shouldTriggerYouTubeRefreshLogin_acceptsSettledGuestPageWithTrustedLoginUrl() {
        assertTrue(
            shouldTriggerYouTubeRefreshLogin(
                pageReady = true,
                hasYtcfg = true,
                hasLiveSessionSignal = false,
                loginUrl = "https://accounts.google.com/ServiceLogin?service=youtube"
            )
        )
    }

    @Test
    fun shouldTriggerYouTubeRefreshLogin_rejectsLiveSessionPage() {
        assertFalse(
            shouldTriggerYouTubeRefreshLogin(
                pageReady = true,
                hasYtcfg = true,
                hasLiveSessionSignal = true,
                loginUrl = "https://accounts.google.com/ServiceLogin?service=youtube"
            )
        )
    }

    @Test
    fun resolveYouTubeRefreshLoginUrl_prefersTrustedSignInUrlFromPage() {
        assertEquals(
            "https://accounts.google.com/ServiceLogin?service=youtube&continue=https://music.youtube.com/",
            resolveYouTubeRefreshLoginUrl(
                currentUrl = "https://music.youtube.com/",
                signInUrl = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https://music.youtube.com/",
                hasYtcfg = true
            )
        )
    }

    @Test
    fun resolveYouTubeRefreshLoginUrl_buildsGoogleFallbackForGuestPage() {
        assertEquals(
            "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F",
            resolveYouTubeRefreshLoginUrl(
                currentUrl = "https://music.youtube.com/",
                signInUrl = "",
                hasYtcfg = true
            )
        )
    }

    @Test
    fun resolveObservedYouTubeAuthUser_fallsBackToPageSessionIndex() {
        assertEquals(
            "7",
            resolveObservedYouTubeAuthUser(
                capturedAuthUser = "",
                pageSessionIndex = "7"
            )
        )
    }

    @Test
    fun resolveObservedYouTubeAuthUser_prefersCapturedAuthUser() {
        assertEquals(
            "3",
            resolveObservedYouTubeAuthUser(
                capturedAuthUser = "3",
                pageSessionIndex = "7"
            )
        )
    }

    @Test
    fun shouldAttemptRefresh_skipsFreshValidAuth() {
        val (allowed, reason) = refreshDecision(
            auth = sampleAuth(savedAt = 24L * 60L * 60L * 1000L),
            health = YouTubeAuthHealth(
                state = YouTubeAuthState.Valid,
                ageMs = 60L * 60L * 1000L,
                activeCookieKeys = listOf("SAPISID")
            ),
            now = 25L * 60L * 60L * 1000L,
            force = false
        )

        assertFalse(allowed)
        assertEquals("auth_valid", reason)
    }

    @Test
    fun shouldAttemptRefresh_skipsStaleValidAuthWithoutForce() {
        val (allowed, reason) = refreshDecision(
            auth = sampleAuth(savedAt = 0L),
            health = YouTubeAuthHealth(
                state = YouTubeAuthState.Valid,
                ageMs = 24L * 60L * 60L * 1000L,
                activeCookieKeys = listOf("SAPISID")
            ),
            now = 25L * 60L * 60L * 1000L,
            force = false
        )

        assertFalse(allowed)
        assertEquals("auth_valid", reason)
    }

    private fun refreshDecision(
        auth: YouTubeAuthBundle,
        health: YouTubeAuthHealth,
        now: Long,
        force: Boolean
    ): Pair<Boolean, String> {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val manager = YouTubeAuthAutoRefreshManager(
            httpClientProvider = { okhttp3.OkHttpClient() },
            context = context,
            authStore = RefreshTestAuthStore(auth),
            awaitWebViewRoute = { true }
        )
        return manager.shouldAttemptRefreshForTest(auth, health, now, force)
    }

    private fun sampleAuth(savedAt: Long): YouTubeAuthBundle {
        return YouTubeAuthBundle(
            cookies = linkedMapOf(
                "SID" to "sid-value",
                "SAPISID" to "sap-value"
            ),
            savedAt = savedAt
        ).normalized(savedAt = savedAt)
    }

    @Test
    fun `keeps session instead of opening sign-in page when login cookies are intact`() {
        // 页面没暴露会话信号但 cookie 还在，跳登录页在用户看来就是掉登录态
        assertFalse(
            shouldTriggerYouTubeRefreshLogin(
                pageReady = true,
                hasYtcfg = true,
                hasLiveSessionSignal = false,
                loginUrl = "https://accounts.google.com/ServiceLogin?service=youtube",
                hasActiveSessionCookies = true
            )
        )
    }

    @Test
    fun `still signs in when no login cookies are held`() {
        assertTrue(
            shouldTriggerYouTubeRefreshLogin(
                pageReady = true,
                hasYtcfg = true,
                hasLiveSessionSignal = false,
                loginUrl = "https://accounts.google.com/ServiceLogin?service=youtube",
                hasActiveSessionCookies = false
            )
        )
    }

    @Test
    fun `salvages the http only identity cookies the archive never captured`() {
        // 存档里从来没有 HSID 和 LOGIN_INFO, 浏览器里一直都在
        val salvaged = collectSalvageableYouTubeIdentityCookies(
            persistedCookies = mapOf(
                "SID" to "sid-value",
                "SAPISID" to "sapisid-value",
                "__Secure-1PSID" to "1psid-value"
            ),
            observedCookies = mapOf(
                "SID" to "sid-value",
                "SAPISID" to "sapisid-value",
                "__Secure-1PSID" to "1psid-value",
                "HSID" to "hsid-value",
                "LOGIN_INFO" to "login-info-value"
            )
        )

        assertEquals(
            mapOf("HSID" to "hsid-value", "LOGIN_INFO" to "login-info-value"),
            salvaged
        )
    }

    @Test
    fun `salvages nothing once the archive already holds every identity cookie`() {
        val salvaged = collectSalvageableYouTubeIdentityCookies(
            persistedCookies = mapOf(
                "SID" to "sid-value",
                "HSID" to "hsid-value",
                "LOGIN_INFO" to "login-info-value"
            ),
            observedCookies = mapOf(
                "SID" to "sid-value",
                "HSID" to "hsid-rotated",
                "LOGIN_INFO" to "login-info-rotated"
            )
        )

        // 已有值不参与, 免得拿一份被判过游客态的快照覆盖掉有效凭据
        assertTrue(salvaged.isEmpty())
    }

    @Test
    fun `salvages nothing from an anonymous observation`() {
        val salvaged = collectSalvageableYouTubeIdentityCookies(
            persistedCookies = mapOf("SID" to "sid-value"),
            observedCookies = mapOf(
                "VISITOR_INFO1_LIVE" to "visitor-value",
                "YSC" to "ysc-value",
                "NID" to "nid-value"
            )
        )

        assertTrue(salvaged.isEmpty())
    }

    @Test
    fun `leaves non identity cookies out of the salvage`() {
        val salvaged = collectSalvageableYouTubeIdentityCookies(
            persistedCookies = mapOf("SID" to "sid-value"),
            observedCookies = mapOf(
                "SID" to "sid-value",
                "HSID" to "hsid-value",
                "VISITOR_INFO1_LIVE" to "visitor-value",
                "YSC" to "ysc-value",
                "PREF" to "pref-value"
            )
        )

        assertEquals(mapOf("HSID" to "hsid-value"), salvaged)
    }

    @Test
    fun `skips blank observed values so a cleared cookie never lands in the archive`() {
        val salvaged = collectSalvageableYouTubeIdentityCookies(
            persistedCookies = mapOf("SID" to "sid-value"),
            observedCookies = mapOf(
                "SID" to "sid-value",
                "HSID" to "",
                "LOGIN_INFO" to "login-info-value"
            )
        )

        assertEquals(mapOf("LOGIN_INFO" to "login-info-value"), salvaged)
    }

    @Test
    fun `merging a salvage only adds keys and keeps every persisted value`() {
        val persisted = YouTubeAuthBundle(
            cookies = linkedMapOf(
                "SID" to "sid-value",
                "SAPISID" to "sapisid-value"
            ),
            cookieHeader = "SID=sid-value; SAPISID=sapisid-value",
            savedAt = 1_000L
        )

        val merged = mergeYouTubeAuthBundle(
            base = persisted,
            observedCookies = mapOf("HSID" to "hsid-value")
        )

        assertEquals("sid-value", merged.cookies["SID"])
        assertEquals("sapisid-value", merged.cookies["SAPISID"])
        assertEquals("hsid-value", merged.cookies["HSID"])
        // 只补 cookie 不该顺手刷新时间戳, 否则会盖掉刷新新鲜度判断
        assertEquals(1_000L, merged.savedAt)
    }
}
