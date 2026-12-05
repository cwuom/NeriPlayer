package moe.ouom.neriplayer.platform.youtube.api.auth
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthState

import moe.ouom.neriplayer.platform.youtube.api.transport.YOUTUBE_DEFAULT_WEB_USER_AGENT
import moe.ouom.neriplayer.platform.youtube.api.transport.accountSessionIdentity
import moe.ouom.neriplayer.platform.youtube.api.transport.buildAuthCacheFingerprint
import moe.ouom.neriplayer.platform.youtube.api.transport.buildBootstrapAuthFingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeAuthBundleTest {

    @Test
    fun parseCookieHeader_shouldSplitCookiePairs() {
        val parsed = parseCookieHeader("SAPISID=abc; __Secure-1PAPISID=def; VISITOR_INFO1_LIVE=ghi")

        assertEquals("abc", parsed["SAPISID"])
        assertEquals("def", parsed["__Secure-1PAPISID"])
        assertEquals("ghi", parsed["VISITOR_INFO1_LIVE"])
    }

    @Test
    fun normalized_shouldBackfillCookieHeaderFromCookieMap() {
        val bundle = YouTubeAuthBundle(
            cookies = linkedMapOf(
                "SAPISID" to "abc",
                "__Secure-1PAPISID" to "def"
            )
        ).normalized(savedAt = 123L)

        assertTrue(bundle.cookieHeader.contains("SAPISID=abc"))
        assertTrue(bundle.cookieHeader.contains("__Secure-1PAPISID=def"))
        assertEquals(123L, bundle.savedAt)
    }

    @Test
    fun isUsable_shouldRequireAuthSignal() {
        assertFalse(YouTubeAuthBundle().isUsable())
        assertTrue(YouTubeAuthBundle(authorization = "SAPISIDHASH 1_abc").isUsable())
        assertFalse(
            YouTubeAuthBundle(
                cookies = mapOf("LOGIN_INFO" to "visitor-token")
            ).isUsable()
        )
        assertTrue(
            YouTubeAuthBundle(
                cookies = mapOf("__Secure-1PAPISID" to "cookie-value")
            ).isUsable()
        )
    }

    @Test
    fun hasEffectiveAuth_acceptsAuthorizationWithoutLoginCookies() {
        val bundle = YouTubeAuthBundle(
            authorization = "SAPISIDHASH 123_hash",
            savedAt = 1_000L
        )

        assertTrue(bundle.hasEffectiveAuth())
        assertFalse(bundle.hasLoginCookies())
    }

    @Test
    fun hasEffectiveAuth_rejectsVisitorOnlyCookies() {
        val bundle = YouTubeAuthBundle(
            cookies = mapOf("VISITOR_INFO1_LIVE" to "visitor")
        )

        assertFalse(bundle.hasEffectiveAuth())
    }

    @Test
    fun evaluateYouTubeAuthHealth_shouldReturnMissingWithoutImportantCookies() {
        val health = evaluateYouTubeAuthHealth(
            YouTubeAuthBundle(
                cookies = mapOf("VISITOR_INFO1_LIVE" to "visitor")
            ),
            now = 1_000L
        )

        assertEquals(YouTubeAuthState.Missing, health.state)
        assertFalse(health.shouldPromptRelogin)
    }

    @Test
    fun evaluateYouTubeAuthHealth_shouldReturnValidForAuthorizationOnly() {
        val health = evaluateYouTubeAuthHealth(
            YouTubeAuthBundle(
                authorization = "SAPISIDHASH 123_hash",
                savedAt = 1_000L
            ),
            now = 2_000L
        )

        assertEquals(YouTubeAuthState.Valid, health.state)
        assertTrue(health.loginCookieKeys.isEmpty())
        assertTrue(health.activeCookieKeys.isEmpty())
        assertFalse(health.shouldPromptRelogin)
    }

    @Test
    fun evaluateYouTubeAuthHealth_shouldTreatLoginInfoOnlyAsMissing() {
        val health = evaluateYouTubeAuthHealth(
            YouTubeAuthBundle(
                cookies = mapOf("LOGIN_INFO" to "token"),
                savedAt = 1_000L
            ),
            now = 2_000L
        )

        assertEquals(YouTubeAuthState.Missing, health.state)
        assertTrue(health.activeCookieKeys.isEmpty())
        assertFalse(health.shouldPromptRelogin)
    }

    @Test
    fun evaluateYouTubeAuthHealth_shouldTreatPsidTsAsActiveSessionCookie() {
        val health = evaluateYouTubeAuthHealth(
            YouTubeAuthBundle(
                cookies = mapOf(
                    "SAPISID" to "login-cookie",
                    "__Secure-1PSIDTS" to "session"
                ),
                savedAt = 1_000L
            ),
            now = 2_000L
        )

        assertEquals(YouTubeAuthState.Valid, health.state)
        assertFalse(health.shouldPromptRelogin)
        assertTrue(health.activeCookieKeys.contains("__Secure-1PSIDTS"))
    }

    @Test
    fun evaluateYouTubeAuthHealth_shouldTreatPsidTsOnlyAsMissing() {
        val health = evaluateYouTubeAuthHealth(
            YouTubeAuthBundle(
                cookies = mapOf("__Secure-1PSIDTS" to "session"),
                savedAt = 1_000L
            ),
            now = 2_000L
        )

        assertEquals(YouTubeAuthState.Missing, health.state)
        assertTrue(health.activeCookieKeys.isEmpty())
    }

    @Test
    fun evaluateYouTubeAuthHealth_shouldKeepOldCookiesValidWithoutExpiryCheck() {
        val now = 40L * 24L * 60L * 60L * 1000L
        val bundle = YouTubeAuthBundle(
            cookies = mapOf("SAPISID" to "cookie-value"),
            savedAt = now - (90L * 24L * 60L * 60L * 1000L)
        )

        val health = evaluateYouTubeAuthHealth(bundle, now = now)

        assertEquals(YouTubeAuthState.Valid, health.state)
        assertFalse(health.shouldPromptRelogin)
    }

    @Test
    fun evaluateYouTubeAuthHealth_shouldReturnValidForRecentCookies() {
        val now = 10_000L
        val bundle = YouTubeAuthBundle(
            cookies = mapOf("SAPISID" to "cookie-value"),
            savedAt = now - 1_000L
        )

        val health = evaluateYouTubeAuthHealth(bundle, now = now)

        assertEquals(YouTubeAuthState.Valid, health.state)
        assertFalse(health.shouldPromptRelogin)
    }

    @Test
    fun buildAuthCacheFingerprint_shouldChangeWhenSessionContextChanges() {
        val base = YouTubeAuthBundle(
            cookies = mapOf("SAPISID" to "cookie-value"),
            xGoogAuthUser = "0",
            userAgent = "desktop-a"
        )

        val changedAuthUser = base.copy(xGoogAuthUser = "3")
        val changedUserAgent = base.copy(userAgent = "desktop-b")

        assertNotEquals(
            base.buildAuthCacheFingerprint(userAgent = base.userAgent),
            changedAuthUser.buildAuthCacheFingerprint(userAgent = changedAuthUser.userAgent)
        )
        assertNotEquals(
            base.buildAuthCacheFingerprint(userAgent = base.userAgent),
            changedUserAgent.buildAuthCacheFingerprint(userAgent = changedUserAgent.userAgent)
        )
    }

    @Test
    fun buildBootstrapAuthFingerprint_shouldChangeWhenAuthUserChanges() {
        val base = YouTubeAuthBundle(
            cookies = mapOf("SAPISID" to "cookie-value"),
            xGoogAuthUser = "0",
            userAgent = "RepoUserAgent/1.0"
        )

        val changedAuthUser = base.copy(xGoogAuthUser = "3")

        assertNotEquals(
            base.buildBootstrapAuthFingerprint(),
            changedAuthUser.buildBootstrapAuthFingerprint()
        )
    }

    @Test
    fun buildBootstrapAuthFingerprint_shouldNormalizeMobileUserAgent() {
        val mobileAuth = YouTubeAuthBundle(
            cookies = mapOf("SAPISID" to "cookie-value"),
            xGoogAuthUser = "0",
            userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_7 like Mac OS X)"
        )
        val desktopAuth = mobileAuth.copy(userAgent = YOUTUBE_DEFAULT_WEB_USER_AGENT)

        assertEquals(
            desktopAuth.buildBootstrapAuthFingerprint(),
            mobileAuth.buildBootstrapAuthFingerprint()
        )
    }

    @Test
    fun buildBootstrapAuthFingerprint_signedOutIgnoresPerResponseVisitorCookies() {
        val base = YouTubeAuthBundle(
            cookieHeader = "VISITOR_INFO1_LIVE=visitor-a; YSC=ysc-a; __Secure-ROLLOUT_TOKEN=rollout-a",
            userAgent = YOUTUBE_DEFAULT_WEB_USER_AGENT
        )
        // 实测游客态每次播放后连 VISITOR_INFO1_LIVE 都会被响应换掉，指纹跟着变会让每次播放都重建会话
        val churned = base.copy(
            cookieHeader = "VISITOR_INFO1_LIVE=visitor-b; YSC=ysc-b; " +
                "__Secure-ROLLOUT_TOKEN=rollout-b; VISITOR_PRIVACY_METADATA=privacy"
        )
        val signedIn = base.copy(cookieHeader = "SAPISID=sap-value; VISITOR_INFO1_LIVE=visitor-a")

        assertEquals(base.buildBootstrapAuthFingerprint(), churned.buildBootstrapAuthFingerprint())
        assertNotEquals(base.buildBootstrapAuthFingerprint(), signedIn.buildBootstrapAuthFingerprint())
        assertEquals(base.accountSessionIdentity(), churned.accountSessionIdentity())
        assertNotEquals(base.accountSessionIdentity(), signedIn.accountSessionIdentity())
    }
}
