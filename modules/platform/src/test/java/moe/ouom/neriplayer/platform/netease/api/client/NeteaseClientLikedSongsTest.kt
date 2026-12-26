package moe.ouom.neriplayer.platform.netease.api.client

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.netease.crypto.CryptoMode
import moe.ouom.neriplayer.platform.netease.playlist.parseNeteaseLikedPlaylistId
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyMap
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.spy
import org.mockito.Mockito.verify
import java.io.IOException

class NeteaseClientLikedSongsTest {

    @Test
    fun `liking a song uses the radio like weapi contract with default playback time`() {
        val response = """{"code":200,"playlistId":88}"""
        val client = clientWithResponse(response)

        assertEquals(response, client.likeSong(42L))

        val params = mapOf<String, Any>(
            "alg" to "itembased",
            "trackId" to "42",
            "like" to true,
            "time" to "3"
        )
        verify(client).callWeApi("/radio/like", params, true)
        verify(client).request(
            "https://music.163.com/weapi/radio/like",
            params,
            CryptoMode.WEAPI,
            "POST",
            true,
            false
        )
    }

    @Test
    fun `unliking a song keeps the boolean and explicit playback time`() {
        val client = clientWithResponse("""{"code":200}""")

        client.likeSong(42L, like = false, time = 12L)

        verify(client).request(
            "https://music.163.com/weapi/radio/like",
            mapOf("alg" to "itembased", "trackId" to "42", "like" to false, "time" to "12"),
            CryptoMode.WEAPI,
            "POST",
            true,
            false
        )
    }

    @Test
    fun `liked playlist requires owned special type and a positive id regardless of name`() {
        val client = clientWithResponse(
            """
            {"code":200,"playlist":[
              {"id":10,"name":"我喜欢的音乐备份","specialType":0,"creator":{"userId":7}},
              {"id":11,"name":"我喜欢的音乐","specialType":5,"creator":{"userId":8}},
              {"id":0,"name":"我喜欢的音乐","specialType":5,"creator":{"userId":7}},
              {"id":-12,"name":"我喜欢的音乐","specialType":5,"creator":{"userId":7}},
              {"id":88,"name":"renamed favorites","specialType":5,"creator":{"userId":7}}
            ]}
            """.trimIndent()
        )

        val result = JSONObject(client.getLikedPlaylistId(7L))

        assertEquals(200, result.getInt("code"))
        assertEquals(88L, result.getLong("playlistId"))
    }

    @Test
    fun `ordinary playlists named like favorites cannot become the liked playlist`() {
        val client = clientWithResponse(
            """{"code":200,"playlist":[
              {"id":10,"name":"我喜欢的音乐","specialType":0,"creator":{"userId":7}},
              {"id":11,"name":"我喜欢的音乐","specialType":5,"creator":{"userId":8}}
            ]}"""
        )

        assertEquals(404, JSONObject(client.getLikedPlaylistId(7L)).getInt("code"))
    }

    @Test
    fun `a successful playlist lookup can confirm that the liked playlist is absent`() {
        for (response in listOf(
            """{"code":200,"playlist":[]}""",
            """{"code":200,"playlist":[{"id":10,"specialType":0,"creator":{"userId":7}}]}"""
        )) {
            val raw = clientWithResponse(response).getLikedPlaylistId(7L)
            val parsed = parseNeteaseLikedPlaylistId(raw)

            assertEquals(404, JSONObject(raw).getInt("code"))
            assertTrue(parsed.success)
            assertNull(parsed.playlistId)
        }
    }

    @Test
    fun `a missing or malformed playlist list cannot confirm that favorites are absent`() {
        for (response in listOf(
            """{"code":200}""",
            """{"code":200,"playlist":null}""",
            """{"code":200,"playlist":{}}""",
            """{"code":200,"playlist":"invalid"}"""
        )) {
            val raw = clientWithResponse(response).getLikedPlaylistId(7L)
            val parsed = parseNeteaseLikedPlaylistId(raw)

            assertEquals(500, JSONObject(raw).getInt("code"))
            assertFalse(parsed.success)
            assertNull(parsed.playlistId)
        }
    }

    @Test
    fun `liked playlist without a positive id is not a usable write target`() {
        val client = clientWithResponse(
            """{"code":200,"playlist":[
              {"specialType":5,"creator":{"userId":7}},
              {"id":0,"specialType":5,"creator":{"userId":7}},
              {"id":-12,"specialType":5,"creator":{"userId":7}}
            ]}"""
        )

        assertEquals(404, JSONObject(client.getLikedPlaylistId(7L)).getInt("code"))
    }

    @Test
    fun `upstream errors retain their code and message even if a playlist is present`() {
        val responses = listOf(
            """{"code":301,"message":"login required"}""",
            """{"code":301,"message":"session expired","playlist":[
              {"id":88,"specialType":5,"creator":{"userId":7}}
            ]}""",
            """{"code":404,"message":"liked playlist not found"}""",
            """{"code":503,"message":"service unavailable"}""",
            """{"code":500,"message":"service unavailable"}"""
        )

        for (response in responses) {
            assertEquals(response, clientWithResponse(response).getLikedPlaylistId(7L))
        }
    }

    @Test
    fun `zero user id resolves the account before matching the owned liked playlist`() {
        val client = clientWithResponses { url ->
            when (url) {
                "https://music.163.com/weapi/w/nuser/account/get" ->
                    """{"code":200,"profile":{"userId":7}}"""
                "https://music.163.com/weapi/user/playlist" ->
                    """{"code":200,"playlist":[
                      {"id":11,"specialType":5,"creator":{"userId":8}},
                      {"id":88,"specialType":5,"creator":{"userId":7}}
                    ]}"""
                else -> error("Unexpected request: $url")
            }
        }

        val result = JSONObject(client.getLikedPlaylistId(0L))

        assertEquals(88L, result.getLong("playlistId"))
        verify(client).request(
            "https://music.163.com/weapi/user/playlist",
            mapOf("uid" to "7", "offset" to "0", "limit" to "1000", "includeVideo" to "true"),
            CryptoMode.WEAPI,
            "POST",
            true,
            false
        )
    }

    @Test
    fun `song liker created without login cannot send a request`() {
        var requests = 0
        val client = clientWithResponses {
            requests++
            """{"code":200}"""
        }
        interceptSession(client.sessionStoreForTest().currentSession()) { requests++ }

        val likeSong = client.createSongLiker()

        assertEquals(301, JSONObject(likeSong(42L)).getInt("code"))
        assertEquals(0, requests)
    }

    @Test
    fun `bound song liker rejects another account before sending a request`() {
        assertBoundSongLikerRejected { client ->
            client.setPersistedCookies(mapOf("MUSIC_U" to "account-b", "__csrf" to "csrf-b"))
        }
    }

    @Test
    fun `bound song liker rejects logout before sending a request`() {
        assertBoundSongLikerRejected { client -> client.logout() }
    }

    @Test
    fun `returning to the same account cannot revive an earlier bound song liker`() {
        assertBoundSongLikerRejected { client ->
            client.setPersistedCookies(mapOf("MUSIC_U" to "account-b", "__csrf" to "csrf-b"))
            client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
        }
    }

    @Test
    fun `bound song liker accepts cookie rotation within the same account session`() {
        val client = NeteaseClient { error("Comment token is outside this test") }
        client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
        val capturedSession = client.sessionStoreForTest().currentSession()
        val requests = mutableListOf<Request>()
        interceptSession(capturedSession) { requests += it }
        val likeSong = client.createSongLiker()

        client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "rotated-csrf"))

        assertSame(capturedSession, client.sessionStoreForTest().currentSession())
        assertEquals(200, JSONObject(likeSong(42L)).getInt("code"))
        assertEquals(1, requests.size)
        assertEquals("/eapi/radio/like", requests.single().url.encodedPath)
        assertTrue("__csrf=rotated-csrf" in requests.single().header("Cookie").orEmpty())
    }

    @Test
    fun `a song whose like got no clear answer stays away from the web endpoint`() {
        val refused = """{"code":524}"""
        val cases = listOf(
            "invalid" to listOf("/eapi/radio/like", "/eapi/radio/like"),
            null to listOf("/eapi/radio/like", "/eapi/radio/like"),
            """{"code":405}""" to listOf("/eapi/radio/like", "/eapi/radio/like", "/weapi/radio/like")
        )
        for ((first, expected) in cases) {
            val client = NeteaseClient { error("Comment token is outside this test") }
            client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
            val account = client.sessionStoreForTest().currentSession()
            val paths = mutableListOf<String>()
            account.setOkHttpClientForTest(account.okHttpClient.newBuilder().addInterceptor { chain ->
                paths += chain.request().url.encodedPath
                val answer = if (paths.size > 1) refused else first ?: throw IOException("timeout")
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(answer.toResponseBody("application/json".toMediaType())).build()
            }.build())
            val likeSong = client.createSongLiker()

            runCatching { likeSong(42L) }

            assertEquals(refused, likeSong(42L))
            assertEquals("$first", expected, paths)
        }
    }

    @Test
    fun `changes that must not happen twice are sent without a second try`() {
        val client = NeteaseClient { error("Comment token is outside this test") }
        client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
        val account = client.sessionStoreForTest().currentSession()
        val repeatable = mutableListOf<Boolean>()
        account.setOkHttpClientForTest(account.okHttpClient.newBuilder().addInterceptor { chain ->
            repeatable += chain.retryOnConnectionFailure
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"code":200,"id":7}""".toResponseBody("application/json".toMediaType())).build()
        }.build())

        checkNotNull(client.openFavoriteSession()).setLiked(1L, true)
        checkNotNull(client.openFavoriteSession(once = true)).run {
            createPlaylist("trip")
            setLiked(1L, false)
            removeFromPlaylist(7L, listOf(1L))
            addToPlaylist(7L, listOf(1L))
        }
        client.createSongLiker(once = true)(1L)

        assertEquals("what the app does itself stays as it was", listOf(true, false, false, false, false, false), repeatable)
    }

    @Test
    fun `account switching after the identity check cannot change the request session`() {
        val store = spy(NeteaseRequestSessionStore())
        val client = NeteaseClient({ error("Comment token is outside this test") }, store)
        client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
        val capturedSession = store.currentSession()
        val replacementSession = NeteaseRequestSession(
            mapOf("MUSIC_U" to "account-b", "__csrf" to "csrf-b")
        )
        val accountRequests = mutableListOf<String>()
        interceptSession(capturedSession) { accountRequests += "account-a" }
        interceptSession(replacementSession) { accountRequests += "account-b" }
        doReturn(capturedSession, capturedSession, replacementSession).`when`(store).currentSession()
        val likeSong = client.createSongLiker()

        assertEquals(200, JSONObject(likeSong(42L)).getInt("code"))
        assertEquals(listOf("account-a"), accountRequests)
    }

    @Test
    fun `a rejected favorite keeps the code and message from NetEase`() {
        val session = favoriteSession("""{"code":524,"message":"environment check failed"}""")

        val error = assertThrows(NeteaseApiException::class.java) { session.setLiked(42L, true) }

        assertEquals(524, error.code)
        assertEquals("environment check failed", error.serverMessage)
    }

    @Test
    fun `likes leave as one desktop client without the web session cookies`() {
        val client = NeteaseClient { error("Comment token is outside this test") }
        client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
        val account = client.sessionStoreForTest().currentSession()
        val requests = mutableListOf<Request>()
        account.setOkHttpClientForTest(account.okHttpClient.newBuilder().addInterceptor { chain ->
            requests += chain.request()
            assertSame("the session jar would add the web client's version", CookieJar.NO_COOKIES, chain.cookieJar)
            assertFalse("the sign-in must not follow a redirect elsewhere", chain.followRedirects)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"code":200}""".toResponseBody("application/json".toMediaType())).build()
        }.build())
        val session = checkNotNull(client.openFavoriteSession())

        session.setLiked(42L, true)
        session.setLiked(42L, false)
        client.createSongLiker()(43L)

        assertEquals(List(3) { "/eapi/radio/like" }, requests.map { it.url.encodedPath })
        val devices = requests.map { it.header("Cookie").orEmpty().substringAfter("deviceId=", "").substringBefore(';') }
        assertEquals(1, devices.distinct().size)
        assertTrue(devices.first().isNotEmpty())
    }

    @Test
    fun `a song that is already liked counts as liked but not as taken back`() {
        val session = favoriteSession("""{"code":502}""")

        session.setLiked(42L, true)
        val error = assertThrows(NeteaseApiException::class.java) { session.setLiked(42L, false) }

        assertEquals(502, error.code)
    }

    @Test
    fun `a favorite response without a code is not treated as saved`() {
        assertThrows(IOException::class.java) { favoriteSession("{}").setLiked(42L, true) }
    }

    @Test
    fun `saving a playlist asks for a fresh token each time and removing one asks for none`() = runBlocking {
        val requests = mutableListOf<Request>()
        var tokens = 0
        val session = favoriteSession("""{"code":200}""", token = { "token-${++tokens}" }) { requests += it }

        assertThrows(IllegalArgumentException::class.java) { runBlocking { session.setPlaylistSubscribed(0L, true) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { session.setPlaylistSubscribed(-1L, false) } }
        assertEquals(0, tokens)
        session.setPlaylistSubscribed(91L, true)
        session.setPlaylistSubscribed(91L, false)
        session.setPlaylistSubscribed(91L, true)

        val save = "/weapi/playlist/subscribe"
        assertEquals(listOf(save, "/weapi/playlist/unsubscribe", save), requests.map { it.url.encodedPath })
        assertEquals(listOf("token-1", null, "token-2"), requests.map { it.header("X-antiCheatToken") })
        assertTrue(requests.all { it.method == "POST" && it.url.queryParameter("csrf_token") == "csrf-a" })
    }

    @Test
    fun `playlist favorites leave as the web player without the session's client identity`() = runBlocking {
        val client = NeteaseClient { "token" }
        client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
        val account = client.sessionStoreForTest().currentSession()
        val requests = mutableListOf<Request>()
        account.setOkHttpClientForTest(account.okHttpClient.newBuilder().addInterceptor { chain ->
            requests += chain.request()
            assertSame("the session jar would add os=pc again", CookieJar.NO_COOKIES, chain.cookieJar)
            assertFalse("the sign-in must not follow a redirect elsewhere", chain.followRedirects)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"code":200}""".toResponseBody("application/json".toMediaType())).build()
        }.build())
        val session = checkNotNull(client.openFavoriteSession())

        session.setPlaylistSubscribed(91L, true)
        session.setPlaylistSubscribed(91L, false)

        assertEquals("pc", client.getNeteaseRequestCookies()["os"])
        for (cookies in requests.map { it.header("Cookie").orEmpty().split("; ") }) {
            assertTrue("MUSIC_U=account-a" in cookies)
            assertEquals(listOf("os=web"), cookies.filter { it.startsWith("os=") || it.startsWith("appver=") })
        }
        assertEquals(2, requests.size)
    }

    @Test
    fun `saving a playlist still goes out when no token can be had`() = runBlocking {
        for (token in listOf<suspend () -> String>({ "" }, { throw IOException("no WebView") })) {
            val requests = mutableListOf<Request>()

            favoriteSession("""{"code":200}""", token) { requests += it }.setPlaylistSubscribed(91L, true)

            assertEquals("/weapi/playlist/subscribe", requests.single().url.encodedPath)
            assertNull(requests.single().header("X-antiCheatToken"))
        }
    }

    @Test
    fun `a token page that never answers does not hold the playlist back`() = runTest {
        val requests = mutableListOf<Request>()

        assertTrue(
            favoriteSession("""{"code":200}""", { awaitCancellation() }) { requests += it }.setPlaylistSubscribed(91L, true)
        )

        assertNull(requests.single().header("X-antiCheatToken"))
    }

    @Test
    fun `a change that is no longer wanted once the token is there is not sent`() = runBlocking {
        var requests = 0
        var tokens = 0
        val session = favoriteSession("""{"code":200}""", { tokens++; "token" }) { requests++ }

        assertFalse(session.setPlaylistSubscribed(91L, true) { tokens == 0 })
        assertEquals(1 to 0, tokens to requests)
    }

    @Test
    fun `a playlist that is already saved counts as saved but not as removed`() = runBlocking {
        val session = favoriteSession("""{"code":501}""")

        session.setPlaylistSubscribed(91L, true)

        assertEquals(501, subscriptionRejection(session, subscribed = false).code)
    }

    @Test
    fun `playlist favorites require a success code and preserve NetEase rejections`() {
        val error = subscriptionRejection(favoriteSession("""{"code":405,"message":"too often"}"""), subscribed = true)

        assertEquals(405, error.code)
        assertEquals("too often", error.serverMessage)
        assertThrows(IOException::class.java) {
            runBlocking { favoriteSession("{}").setPlaylistSubscribed(91L, false) }
        }
    }

    @Test
    fun `logout during a subscription invalidates both the response and subsequent requests`() {
        val client = NeteaseClient { "token" }
        assertNull(client.openFavoriteSession())
        client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
        var requests = 0
        interceptSession(client.sessionStoreForTest().currentSession()) {
            requests++
            client.logout()
        }
        val session = checkNotNull(client.openFavoriteSession())

        for (subscribed in listOf(true, false)) {
            assertThrows(IllegalStateException::class.java) {
                runBlocking { session.setPlaylistSubscribed(91L, subscribed) }
            }
        }
        assertEquals(1, requests)
    }

    @Test
    fun `logout while the token is fetched sends nothing`() {
        var requests = 0
        lateinit var client: NeteaseClient
        client = NeteaseClient { client.logout(); "token" }
        client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
        interceptSession(client.sessionStoreForTest().currentSession()) { requests++ }
        val session = checkNotNull(client.openFavoriteSession())

        assertThrows(IllegalStateException::class.java) { runBlocking { session.setPlaylistSubscribed(91L, true) } }
        assertEquals(0, requests)
    }

    @Test
    fun `an account that changes while the web session is prepared is left alone`() {
        val changes = listOf<(NeteaseClient) -> Unit>(
            { it.logout() }, { it.setPersistedCookies(mapOf("MUSIC_U" to "account-b")) }
        )
        for (change in changes) {
            for (subscribed in listOf(true, false)) {
                val client = NeteaseClient { "token" }
                client.setPersistedCookies(mapOf("MUSIC_U" to "account-a"))
                val bound = client.sessionStoreForTest().currentSession()
                val paths = mutableListOf<String>()
                interceptSession(bound) { request ->
                    paths += request.url.encodedPath
                    val csrf = Cookie.Builder().name("__csrf").value("csrf-a").domain(request.url.host).build()
                    bound.cookieJar.saveFromResponse(request.url, listOf(csrf))
                    change(client)
                }
                val session = checkNotNull(client.openFavoriteSession())

                assertThrows(IllegalStateException::class.java) {
                    runBlocking { session.setPlaylistSubscribed(91L, subscribed) }
                }
                assertEquals(listOf("/"), paths)
            }
        }
    }

    @Test
    fun `a favorite session refuses playlist writes after the account changes`() {
        val client = NeteaseClient { error("Comment token is outside this test") }
        client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
        val requests = mutableListOf<Request>()
        interceptSession(client.sessionStoreForTest().currentSession()) { requests += it }
        val session = checkNotNull(client.openFavoriteSession())

        assertEquals(200, JSONObject(session.addToPlaylist(91L, listOf(1L))).getInt("code"))
        client.setPersistedCookies(mapOf("MUSIC_U" to "account-b", "__csrf" to "csrf-b"))
        assertThrows(IllegalStateException::class.java) { session.addToPlaylist(91L, listOf(2L)) }

        assertEquals(listOf("/weapi/playlist/manipulate/tracks"), requests.map { it.url.encodedPath })
    }

    private fun subscriptionRejection(session: NeteaseClient.FavoriteSession, subscribed: Boolean): NeteaseApiException =
        assertThrows(NeteaseApiException::class.java) { runBlocking { session.setPlaylistSubscribed(91L, subscribed) } }

    private fun favoriteSession(
        response: String,
        token: suspend () -> String = { error("Comment token is outside this test") },
        onRequest: (Request) -> Unit = {}
    ): NeteaseClient.FavoriteSession {
        val client = NeteaseClient { token() }
        client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
        interceptSession(client.sessionStoreForTest().currentSession(), response, onRequest)
        return checkNotNull(client.openFavoriteSession())
    }

    private fun assertBoundSongLikerRejected(changeAccount: (NeteaseClient) -> Unit) {
        var requests = 0
        val client = clientWithResponses {
            requests++
            """{"code":200}"""
        }
        client.setPersistedCookies(mapOf("MUSIC_U" to "account-a", "__csrf" to "csrf-a"))
        interceptSession(client.sessionStoreForTest().currentSession()) { requests++ }
        val likeSong = client.createSongLiker()

        changeAccount(client)
        interceptSession(client.sessionStoreForTest().currentSession()) { requests++ }

        assertEquals(301, JSONObject(likeSong(42L)).getInt("code"))
        assertEquals(0, requests)
    }

    private fun interceptSession(
        session: NeteaseRequestSession,
        response: String = """{"code":200}""",
        onRequest: (Request) -> Unit
    ) {
        val offlineClient = session.okHttpClient.newBuilder().addInterceptor { chain ->
            onRequest(chain.request())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(response.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        session.setOkHttpClientForTest(offlineClient)
    }

    private fun clientWithResponse(response: String): NeteaseClient = clientWithResponses { response }

    private fun clientWithResponses(response: (String) -> String): NeteaseClient {
        val client = spy(NeteaseClient { error("Comment token is outside this test") })
        doAnswer { invocation -> response(invocation.getArgument(0)) }.`when`(client).request(
            anyString(),
            anyMap(),
            any(CryptoMode::class.java) ?: CryptoMode.WEAPI,
            anyString(),
            anyBoolean(),
            anyBoolean()
        )
        return client
    }
}
