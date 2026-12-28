package moe.ouom.neriplayer.platform.netease.api.client

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.platform.netease.api.request.buildNeteaseCloudParams
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class NeteaseClientTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun songDetailBatchesKeepTheCallerSessionAndPrepareWeapiOffThread() = runTest {
        val caller = Thread.currentThread()
        val store = mock(NeteaseRequestSessionStore::class.java)
        val session = mock(NeteaseRequestSession::class.java)
        val snapshots = ConcurrentLinkedQueue<Thread>()
        val preparations = ConcurrentLinkedQueue<Thread>()
        val callerReads = AtomicInteger()
        val requests = ConcurrentLinkedQueue<Request>()
        val url = "https://music.163.com/weapi/v3/song/detail".toHttpUrl()
        `when`(store.currentSession()).thenAnswer {
            snapshots.add(Thread.currentThread())
            session
        }
        // 构造请求时读取 csrf，位置在加密之后、填充表单之前
        `when`(session.requestCookiesForUrl(url)).thenAnswer {
            preparations.add(Thread.currentThread())
            mapOf("__csrf" to "original")
        }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests.add(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"code":200}""".toResponseBody()).build()
        }.build()
        `when`(session.okHttpClient).thenReturn(http)
        val client = NeteaseClient(commentCheckToken = { error("unexpected token") }, sessionStore = store)
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            (0 until 10).map { page ->
                async(Dispatchers.Main) {
                    client.getSongDetailCancellable(object : AbstractList<Long>() {
                        override val size = 300
                        override fun get(index: Int): Long {
                            if (Thread.currentThread() === caller) callerReads.incrementAndGet()
                            return page * 300L + index + 1
                        }
                    })
                }
            }.awaitAll()
            assertEquals(List(10) { caller }, snapshots.toList())
            assertEquals(0, callerReads.get())
            assertEquals(10, preparations.size)
            assertFalse(preparations.contains(caller))
            assertEquals(10, requests.size)
            requests.forEach { request ->
                assertEquals("original", request.url.queryParameter("csrf_token"))
                val form = request.body as FormBody
                assertEquals(listOf("params", "encSecKey"), (0 until form.size).map(form::name))
            }
        } finally {
            Dispatchers.resetMain()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun mergeRequestCookies_keepsRuntimeSessionCookies() {
        val cookies = mergeNeteaseRequestCookies(
            persistedCookies = linkedMapOf(
                "MUSIC_U" to "persisted-session",
                "__csrf" to "persisted-csrf",
                "NMTID" to "persisted-context"
            ),
            runtimeCookies = linkedMapOf(
                "MUSIC_U" to "runtime-session",
                "NMTID" to "runtime-context"
            ),
            requestContextCookies = linkedMapOf(
                "__remember_me" to "true",
                "NMTID" to "generated-context"
            )
        )

        assertEquals("runtime-session", cookies["MUSIC_U"])
        assertEquals("persisted-csrf", cookies["__csrf"])
        assertEquals("runtime-context", cookies["NMTID"])
        assertEquals("true", cookies["__remember_me"])
        assertEquals("pc", cookies["os"])
        assertEquals("8.10.35", cookies["appver"])
    }

    @Test
    fun setPersistedCookies_dropsThePreviousLoginSession() {
        val client = NeteaseClient { error("Comment token is outside this test") }

        client.setPersistedCookies(mapOf("MUSIC_U" to "previous-session"))
        client.setPersistedCookies(emptyMap())

        assertFalse(client.getCookies().containsKey("MUSIC_U"))
    }

    @Test
    fun sessionStore_keepsLateCookiesInTheOriginalAccountSession() {
        val store = NeteaseRequestSessionStore()
        val accountA = store.setPersistedCookies(mapOf("MUSIC_U" to "account-a"))
        val accountB = store.setPersistedCookies(mapOf("MUSIC_U" to "account-b"))
        val requestUrl = "https://music.163.com/".toHttpUrl()

        accountA.cookieJar.saveFromResponse(
            requestUrl,
            listOf(newCookie("__csrf", "late-account-a"))
        )

        assertNotSame(accountA, accountB)
        assertEquals("late-account-a", accountA.requestCookiesForUrl(requestUrl)["__csrf"])
        assertFalse(accountB.requestCookiesForUrl(requestUrl).containsKey("__csrf"))
        assertFalse(store.currentSession().requestCookiesForUrl(requestUrl).containsKey("__csrf"))
    }

    @Test
    fun sessionStore_preservesSessionWhenOnlyRuntimeCookiesChange() {
        val store = NeteaseRequestSessionStore()
        val original = store.setPersistedCookies(
            mapOf("MUSIC_U" to "account-a", "__csrf" to "old-session")
        )
        val replacement = store.setPersistedCookies(
            mapOf("MUSIC_U" to "account-a", "__csrf" to "new-session")
        )

        assertEquals(original, replacement)
        assertEquals("new-session", replacement.requestCookiesForUrl(
            "https://music.163.com/".toHttpUrl()
        )["__csrf"])
    }

    @Test
    fun sessionStore_doesNotRestoreAnOlderAccountSnapshotAfterSwitching() {
        val store = NeteaseRequestSessionStore()
        val accountA = mapOf("MUSIC_U" to "account-a", "__csrf" to "a-session")
        val accountB = mapOf("MUSIC_U" to "account-b", "__csrf" to "b-session")

        val firstAccountSession = store.setPersistedCookies(accountA)
        val secondAccountSession = store.setPersistedCookies(accountB)
        val restoredAccountSession = store.setPersistedCookies(accountA)

        assertNotSame(firstAccountSession, secondAccountSession)
        assertNotSame(secondAccountSession, restoredAccountSession)
        assertEquals("account-a", restoredAccountSession.requestCookiesForUrl(
            "https://music.163.com/".toHttpUrl()
        )["MUSIC_U"])
    }

    @Test
    fun requestCookies_includePersonalizationContextBeforeFirstResponse() {
        val client = NeteaseClient { error("Comment token is outside this test") }
        client.setPersistedCookies(mapOf("MUSIC_U" to "login-session"))

        val cookies = client.getNeteaseRequestCookies()

        assertEquals("login-session", cookies["MUSIC_U"])
        assertEquals("true", cookies["__remember_me"])
        assertTrueHexSessionCookie(cookies["_ntes_nuid"])
        assertTrueHexSessionCookie(cookies["NMTID"])
    }

    @Test
    fun musicUOnlyLogin_requiresWeapiSessionPreheat() {
        assertTrue(
            shouldPreheatNeteaseWeapiSession(
                persistedCookies = mapOf("MUSIC_U" to "login-session"),
                requestCookies = emptyMap(),
                usePersistedCookies = true
            )
        )
        assertFalse(
            shouldPreheatNeteaseWeapiSession(
                persistedCookies = mapOf("MUSIC_U" to "login-session"),
                requestCookies = mapOf("__csrf" to "csrf-token"),
                usePersistedCookies = true
            )
        )
        assertFalse(
            shouldPreheatNeteaseWeapiSession(
                persistedCookies = mapOf("MUSIC_U" to "login-session"),
                requestCookies = emptyMap(),
                usePersistedCookies = false
            )
        )
    }

    @Test
    fun radarPlaylistMetadataParams_includeMgcContextAndMetadataLimit() {
        val params = buildNeteaseRadarPlaylistMetadataParams(5_327_906_368L)

        assertEquals("5327906368", params["id"])
        assertEquals("1", params["n"])
        assertEquals("0", params["s"])
        assertEquals("MGC", params["uiPlaylistType"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun radarPlaylistMetadataParams_rejectNonPositivePlaylistId() {
        buildNeteaseRadarPlaylistMetadataParams(0L)
    }

    @Test
    fun cloudParams_encodeOffsetAndLimit() {
        val params = buildNeteaseCloudParams(offset = 200, limit = 500)

        assertEquals("200", params["offset"])
        assertEquals("500", params["limit"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun cloudParams_rejectNegativeOffset() {
        buildNeteaseCloudParams(offset = -1, limit = 100)
    }

    @Test(expected = IllegalArgumentException::class)
    fun cloudParams_rejectUnsupportedLimit() {
        buildNeteaseCloudParams(offset = 0, limit = 1001)
    }

    private fun assertTrueHexSessionCookie(value: String?) {
        assertEquals(32, value?.length)
        assertTrue(value?.all { it in '0'..'9' || it in 'a'..'f' } == true)
    }

    private fun newCookie(name: String, value: String): Cookie {
        return Cookie.Builder()
            .name(name)
            .value(value)
            .domain("music.163.com")
            .path("/")
            .build()
    }
}
