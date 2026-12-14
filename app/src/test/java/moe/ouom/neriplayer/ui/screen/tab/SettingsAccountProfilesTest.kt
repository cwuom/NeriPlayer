package moe.ouom.neriplayer.ui.screen.tab

import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAccountProfile
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeAccountProfileResult
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.SettingsAccountProfile
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.SettingsAccountProfileLoad
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.SettingsAccountAuthorizationSnapshot
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.SettingsYouTubeAccountAuthorizationSnapshot
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.clearYouTubeAccountProfileMemoryForTest
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.loadBiliAccountProfile
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.loadSettingsAccountProfileSafely
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.loadYouTubeAccountProfileIfCurrent
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.parseNeteaseAccountProfile
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.settingsAccountProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class SettingsAccountProfilesTest {
    @Test
    fun `youtube identity follows the account session and survives cookie renewal`() {
        val cookies = linkedMapOf(
            "SAPISID" to "synthetic-first",
            "SID" to "synthetic-first",
            "__Secure-1PSIDTS" to "synthetic-ts-a"
        )
        val first = YouTubeAuthBundle(cookies = cookies, xGoogAuthUser = "1", savedAt = 12L)
        val snapshot = SettingsYouTubeAccountAuthorizationSnapshot(first)
        cookies["SAPISID"] = "synthetic-second"
        assertEquals(false, snapshot.matches(first))
        val copy = first.copy(
            cookies = mapOf(
                "SAPISID" to "synthetic-first",
                "SID" to "synthetic-first",
                "__Secure-1PSIDTS" to "synthetic-ts-a"
            )
        )
        assertEquals(true, snapshot.matches(copy))
        // 续期只换 *PSIDTS/*SIDCC 和时间戳, 仍是同一个账号会话
        val renewed = copy.copy(
            cookies = copy.cookies + mapOf("__Secure-1PSIDTS" to "synthetic-ts-b", "SIDCC" to "synthetic-cc"),
            savedAt = 13L
        )
        assertEquals(true, snapshot.matches(renewed))
        assertEquals(snapshot, SettingsYouTubeAccountAuthorizationSnapshot(renewed))
        assertEquals(false, snapshot.matches(copy.copy(xGoogAuthUser = "2")))
        assertEquals(false, snapshot.matches(copy.copy(cookies = copy.cookies + ("SID" to "synthetic-other"))))
        assertEquals("SettingsYouTubeAccountAuthorizationSnapshot", snapshot.toString())
    }

    @Test
    fun `youtube stale authorization and disabled feature never start the profile request`() = runTest {
        clearYouTubeAccountProfileMemoryForTest()
        val auth = YouTubeAuthBundle(cookieHeader = "SAPISID=synthetic-first; SID=synthetic-first", savedAt = 12L)
        val snapshot = SettingsYouTubeAccountAuthorizationSnapshot(auth)
        var calls = 0
        val load: suspend (YouTubeAuthBundle) -> YouTubeAccountProfileResult = {
            calls++
            YouTubeAccountProfileResult.Loaded(YouTubeAccountProfile("Fixture", null))
        }
        assertEquals(
            SettingsAccountProfileLoad.Unavailable,
            loadYouTubeAccountProfileIfCurrent(snapshot, { auth.copy(xGoogAuthUser = "2") }, { true }, loadProfile = load)
        )
        assertEquals(
            SettingsAccountProfileLoad.Unavailable,
            loadYouTubeAccountProfileIfCurrent(snapshot, { auth }, { false }, loadProfile = load)
        )
        assertEquals(0, calls)
    }

    @Test
    fun `youtube account switch or feature disable while loading discards the old profile`() = runTest {
        clearYouTubeAccountProfileMemoryForTest()
        val initial = YouTubeAuthBundle(cookieHeader = "SAPISID=synthetic-first; SID=synthetic-first", savedAt = 12L)
        val snapshot = SettingsYouTubeAccountAuthorizationSnapshot(initial)
        var current = initial
        assertEquals(SettingsAccountProfileLoad.Unavailable, loadYouTubeAccountProfileIfCurrent(snapshot, { current }, { true }) {
            current = YouTubeAuthBundle(cookieHeader = "SAPISID=synthetic-second; SID=synthetic-second", savedAt = 13L)
            YouTubeAccountProfileResult.Loaded(YouTubeAccountProfile("Old account", "https://example.invalid/old.png"))
        })
        var enabled = true
        assertEquals(SettingsAccountProfileLoad.Unavailable, loadYouTubeAccountProfileIfCurrent(snapshot, { initial }, { enabled }) {
            enabled = false
            YouTubeAccountProfileResult.Loaded(YouTubeAccountProfile("Old account", null))
        })
    }

    @Test
    fun `youtube renewal during the read keeps the profile and requests with the newest cookies`() = runTest {
        clearYouTubeAccountProfileMemoryForTest()
        val initial = YouTubeAuthBundle(
            cookieHeader = "SAPISID=synthetic; SID=synthetic; __Secure-1PSIDTS=synthetic-ts-a",
            savedAt = 12L
        )
        val snapshot = SettingsYouTubeAccountAuthorizationSnapshot(initial)
        val renewed = YouTubeAuthBundle(
            cookieHeader = "SAPISID=synthetic; SID=synthetic; __Secure-1PSIDTS=synthetic-ts-b",
            savedAt = 13L
        )
        var current = renewed
        val requested = mutableListOf<YouTubeAuthBundle>()
        val result = loadYouTubeAccountProfileIfCurrent(snapshot, { current }, { true }) { auth ->
            requested += auth
            current = renewed.copy(
                cookieHeader = "SAPISID=synthetic; SID=synthetic; __Secure-1PSIDTS=synthetic-ts-c",
                savedAt = 14L
            )
            YouTubeAccountProfileResult.Loaded(YouTubeAccountProfile("Fixture", null))
        }
        assertEquals(SettingsAccountProfileLoad.Loaded(SettingsAccountProfile("Fixture", null)), result)
        assertEquals(listOf(renewed), requested)
    }

    @Test
    fun `youtube transient failures are retried before the card reports unavailable`() = runTest {
        clearYouTubeAccountProfileMemoryForTest()
        val auth = YouTubeAuthBundle(cookieHeader = "SAPISID=synthetic; SID=synthetic", savedAt = 12L)
        val snapshot = SettingsYouTubeAccountAuthorizationSnapshot(auth)
        var calls = 0
        val result = loadYouTubeAccountProfileIfCurrent(snapshot, { auth }, { true }, retryDelaysMs = listOf(1L, 1L)) {
            if (++calls < 3) throw IOException("fixture proxy reset")
            YouTubeAccountProfileResult.Loaded(YouTubeAccountProfile("Fixture", null))
        }
        assertEquals(SettingsAccountProfileLoad.Loaded(SettingsAccountProfile("Fixture", null)), result)
        assertEquals(3, calls)

        var failures = 0
        val fallback = loadYouTubeAccountProfileIfCurrent(snapshot, { auth }, { true }, retryDelaysMs = listOf(1L)) {
            failures++
            throw IOException("fixture proxy reset")
        }
        // 同一账号会话读到过的资料在网络失败时继续显示
        assertEquals(SettingsAccountProfileLoad.Loaded(SettingsAccountProfile("Fixture", null)), fallback)
        assertEquals(2, failures)

        val other = SettingsYouTubeAccountAuthorizationSnapshot(
            YouTubeAuthBundle(cookieHeader = "SAPISID=synthetic-other; SID=synthetic-other")
        )
        assertEquals(
            SettingsAccountProfileLoad.Unavailable,
            loadYouTubeAccountProfileIfCurrent(
                other,
                { YouTubeAuthBundle(cookieHeader = "SAPISID=synthetic-other; SID=synthetic-other") },
                { true },
                retryDelaysMs = emptyList()
            ) { throw IOException("fixture proxy reset") }
        )
    }

    @Test
    fun `youtube signed out needs two guest pages in a row and then drops the remembered profile`() = runTest {
        clearYouTubeAccountProfileMemoryForTest()
        val auth = YouTubeAuthBundle(cookieHeader = "SAPISID=synthetic; SID=synthetic", savedAt = 12L)
        val snapshot = SettingsYouTubeAccountAuthorizationSnapshot(auth)
        loadYouTubeAccountProfileIfCurrent(snapshot, { auth }, { true }) {
            YouTubeAccountProfileResult.Loaded(YouTubeAccountProfile("Fixture", null))
        }
        var flaky = 0
        assertEquals(
            SettingsAccountProfileLoad.Loaded(SettingsAccountProfile("Fixture", null)),
            loadYouTubeAccountProfileIfCurrent(snapshot, { auth }, { true }, retryDelaysMs = listOf(1L, 1L)) {
                if (flaky++ == 0) YouTubeAccountProfileResult.SignedOut
                else YouTubeAccountProfileResult.Loaded(YouTubeAccountProfile("Fixture", null))
            }
        )
        var calls = 0
        assertEquals(
            SettingsAccountProfileLoad.SignedOut,
            loadYouTubeAccountProfileIfCurrent(snapshot, { auth }, { true }, retryDelaysMs = listOf(1L, 1L)) {
                calls++
                YouTubeAccountProfileResult.SignedOut
            }
        )
        assertEquals(2, calls)
        assertEquals(
            SettingsAccountProfileLoad.Unavailable,
            loadYouTubeAccountProfileIfCurrent(snapshot, { auth }, { true }, retryDelaysMs = emptyList()) {
                throw IOException("fixture proxy reset")
            }
        )
    }

    @Test
    fun `youtube single guest page never confirms a sign out even on the last attempt`() = runTest {
        clearYouTubeAccountProfileMemoryForTest()
        val auth = YouTubeAuthBundle(cookieHeader = "SAPISID=synthetic; SID=synthetic", savedAt = 12L)
        val snapshot = SettingsYouTubeAccountAuthorizationSnapshot(auth)
        loadYouTubeAccountProfileIfCurrent(snapshot, { auth }, { true }) {
            YouTubeAccountProfileResult.Loaded(YouTubeAccountProfile("Fixture", null))
        }
        val remembered = SettingsAccountProfileLoad.Loaded(SettingsAccountProfile("Fixture", null))

        var errorsThenGuest = 0
        assertEquals(
            remembered,
            loadYouTubeAccountProfileIfCurrent(snapshot, { auth }, { true }, retryDelaysMs = listOf(1L, 1L)) {
                if (errorsThenGuest++ < 2) throw IOException("fixture proxy reset")
                YouTubeAccountProfileResult.SignedOut
            }
        )
        assertEquals(3, errorsThenGuest)

        // 中间隔着一次读取失败的两次游客页不算连续
        var guestErrorGuest = 0
        assertEquals(
            remembered,
            loadYouTubeAccountProfileIfCurrent(snapshot, { auth }, { true }, retryDelaysMs = listOf(1L, 1L)) {
                if (guestErrorGuest++ == 1) throw IOException("fixture proxy reset")
                YouTubeAccountProfileResult.SignedOut
            }
        )
        assertEquals(3, guestErrorGuest)

        clearYouTubeAccountProfileMemoryForTest()
        assertEquals(
            SettingsAccountProfileLoad.Unavailable,
            loadYouTubeAccountProfileIfCurrent(snapshot, { auth }, { true }, retryDelaysMs = emptyList()) {
                YouTubeAccountProfileResult.SignedOut
            }
        )
    }

    @Test
    fun `youtube current account profile maps nickname and avatar without changing authorization`() = runTest {
        clearYouTubeAccountProfileMemoryForTest()
        val auth = YouTubeAuthBundle(cookieHeader = "SAPISID=synthetic-first; SID=synthetic-first", savedAt = 12L)
        val profile = loadYouTubeAccountProfileIfCurrent(SettingsYouTubeAccountAuthorizationSnapshot(auth), { auth }, { true }) {
            YouTubeAccountProfileResult.Loaded(YouTubeAccountProfile(" Fixture ", "//example.invalid/a.png"))
        }
        assertEquals(SettingsAccountProfileLoad.Loaded(SettingsAccountProfile("Fixture", "https://example.invalid/a.png")), profile)
        assertEquals(12L, auth.savedAt)
    }

    @Test
    fun `youtube cancellation propagates and does not turn into a profile`() = runTest {
        val auth = YouTubeAuthBundle(cookieHeader = "SAPISID=synthetic; SID=synthetic", savedAt = 12L)
        val cancelled = CancellationException("fixture cancelled")
        try {
            loadYouTubeAccountProfileIfCurrent(SettingsYouTubeAccountAuthorizationSnapshot(auth), { auth }, { true }) {
                throw cancelled
            }
            fail("Cancellation must propagate")
        } catch (actual: CancellationException) {
            assertSame(cancelled, actual)
        }
    }

    @Test
    fun `netease profile maps only nickname and avatar from a successful account response`() {
        val profile = parseNeteaseAccountProfile(
            """{"code":200,"profile":{"userId":42,"nickname":"  Fixture account  ","avatarUrl":"//example.invalid/avatar.png"},"account":{"id":42}}"""
        )
        assertEquals(SettingsAccountProfile("Fixture account", "https://example.invalid/avatar.png"), profile)
    }

    @Test
    fun `missing failed and incomplete account responses do not fabricate a profile`() {
        for (raw in listOf(
            """{"code":301,"profile":{"userId":42,"nickname":"Old account"}}""",
            """{"code":200}""",
            """{"code":200,"profile":{"userId":0,"nickname":"Unknown account"}}""",
            """{"code":200,"profile":{"userId":42,"nickname":" ","avatarUrl":"https://example.invalid/a.png"}}"""
        )) {
            assertNull(parseNeteaseAccountProfile(raw))
        }
    }

    @Test
    fun `invalid avatars retain a real nickname and use the avatar fallback`() {
        assertEquals(SettingsAccountProfile("Fixture", null), settingsAccountProfile("Fixture", "null"))
        assertEquals(SettingsAccountProfile("Fixture", null), settingsAccountProfile("Fixture", "file:///private/avatar.png"))
        assertEquals(
            SettingsAccountProfile("Fixture", "https://example.invalid/a.png"),
            settingsAccountProfile("Fixture", "http://example.invalid/a.png")
        )
    }

    @Test
    fun `missing or invalid bilibili user ID never initializes a remote client`() = runTest {
        assertNull(loadBiliAccountProfile(SettingsAccountAuthorizationSnapshot(emptyMap())))
        assertNull(loadBiliAccountProfile(SettingsAccountAuthorizationSnapshot(mapOf("DedeUserID" to "0"))))
        assertNull(loadBiliAccountProfile(SettingsAccountAuthorizationSnapshot(mapOf("DedeUserID" to "-1"))))
    }

    @Test
    fun `account identities include authorization changes and never expose their material`() {
        val first = SettingsAccountAuthorizationSnapshot(mapOf("MUSIC_U" to "synthetic-a"))
        val repeated = SettingsAccountAuthorizationSnapshot(mapOf("MUSIC_U" to "synthetic-a"))
        val second = SettingsAccountAuthorizationSnapshot(mapOf("MUSIC_U" to "synthetic-b"))
        assertEquals(first, repeated)
        assertEquals(false, first == second)
        assertEquals(false, first.matches(mapOf("MUSIC_U" to "synthetic-b")))
        assertEquals("SettingsAccountAuthorizationSnapshot", first.toString())
    }

    @Test
    fun `profile clients keep separate authorization snapshots without a shared session observer`() {
        val first = SettingsAccountAuthorizationSnapshot(mapOf("MUSIC_U" to "synthetic-a"))
        val second = SettingsAccountAuthorizationSnapshot(mapOf("MUSIC_U" to "synthetic-b"))
        val firstClient = first.newNeteaseProfileClient()
        val secondClient = second.newNeteaseProfileClient()
        try {
            assertEquals("synthetic-a", firstClient.getNeteaseRequestCookies()["MUSIC_U"])
            assertEquals("synthetic-b", secondClient.getNeteaseRequestCookies()["MUSIC_U"])
            assertEquals("synthetic-a", firstClient.getNeteaseRequestCookies()["MUSIC_U"])
        } finally {
            firstClient.evictConnections()
            secondClient.evictConnections()
        }
    }

    @Test
    fun `network and malformed response failures return no profile`() = runTest {
        assertNull(loadSettingsAccountProfileSafely { throw IOException("fixture unavailable") })
        assertNull(loadSettingsAccountProfileSafely { parseNeteaseAccountProfile("invalid fixture JSON") })
        val profile = SettingsAccountProfile("Fixture", null)
        assertSame(profile, loadSettingsAccountProfileSafely { profile })
    }

    @Test
    fun `profile cancellation propagates instead of being treated as an account failure`() = runTest {
        val cancellation = CancellationException("fixture cancellation")
        try {
            loadSettingsAccountProfileSafely { throw cancellation }
            fail("Cancellation must propagate")
        } catch (actual: CancellationException) {
            assertSame(cancellation, actual)
        }
    }
}
