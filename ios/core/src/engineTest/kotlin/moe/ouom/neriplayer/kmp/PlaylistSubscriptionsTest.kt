package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.app.PlaylistSubscriptions
import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_WEB_USER_AGENT

class PlaylistSubscriptionsTest {
    private val requests = mutableListOf<HttpRequest>()
    private val bodies = mutableListOf<String>()
    private var answer = """{"code":200}"""
    private var onHomePage: suspend () -> Unit = {}
    private val http = object : HttpTransport {
        override suspend fun execute(request: HttpRequest): HttpResponse {
            requests += request
            if (request.method != "GET") return HttpResponse(200, emptyMap(), emptyMap(), answer.encodeToByteArray())
            onHomePage()
            return HttpResponse(200, emptyMap(), mapOf("__csrf" to "fresh"), answer.encodeToByteArray())
        }
    }
    private val transport = NeteaseTransport(http) { bodies += it; mapOf("params" to "sealed") }
    private val saved = CollectionStore(LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())))
    private var isOn = true
    private var token: suspend () -> String? = { "token" }
    private var onPinned: () -> Unit = {}
    private val askedFor = mutableListOf<String>()
    private val subscriptions = PlaylistSubscriptions(
        NeteaseLibrary(transport), session = { transport.pin().also { onPinned() } },
        checkToken = { askedFor += it; token() }, isWanted = { ref, wanted -> isOn && saved.isSaved(ref) == wanted }
    )
    private val list = CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, "91", "Gym")

    private suspend fun signIn(user: String = "a", csrf: String? = "csrf") {
        transport.setCookies(listOfNotNull("MUSIC_U" to user, csrf?.let { "__csrf" to it }, "appver" to "8", "deviceId" to "d").toMap())
    }

    private suspend fun tap(wanted: Boolean): Boolean {
        saved.setSaved(list, wanted)
        return subscriptions.set(list, wanted)
    }

    private fun sent() = requests.map { it.url.substringAfter("music.163.com").substringBefore('?') }

    @Test
    fun changesLeaveAsTheWebPlayerAndOnlySavingCarriesTheToken() = runTest {
        signIn()
        assertTrue(tap(true))
        assertTrue(tap(false))

        assertEquals(listOf("/weapi/playlist/subscribe", "/weapi/playlist/unsubscribe"), sent())
        assertEquals(listOf("""{"id":"91","csrf_token":"csrf","checkToken":"token"}""", """{"id":"91","csrf_token":"csrf"}"""), bodies)
        assertEquals(listOf("token", null), requests.map { it.headers["X-antiCheatToken"] })
        assertEquals(listOf(NETEASE_WEB_USER_AGENT), askedFor)
        for (request in requests) {
            assertEquals(NETEASE_WEB_USER_AGENT, request.headers["User-Agent"])
            assertTrue(request.url.endsWith("?csrf_token=csrf"))
            val cookies = request.headers.getValue("Cookie").split("; ")
            assertTrue("os=web" in cookies && "MUSIC_U=a" in cookies)
            assertFalse(cookies.any { it.startsWith("appver") || it.startsWith("deviceId") || it == "os=pc" })
        }
    }

    @Test
    fun aMissingTokenDoesNotHoldThePlaylistBack() = runTest {
        signIn()
        token = { null }
        tap(true)
        assertEquals(listOf("/weapi/playlist/subscribe"), sent())
        assertNull(requests.single().headers["X-antiCheatToken"])
        assertFalse("checkToken" in bodies.single())
    }

    @Test
    fun aRemovalWaitsForTheSaveInFrontOfIt() = runTest {
        signIn()
        val asked = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<String>()
        token = { asked.complete(Unit); ready.await() }
        saved.setSaved(list, true)
        val save = launch { subscriptions.set(list, true) }
        asked.await()
        saved.setSaved(list, false)
        val remove = launch { subscriptions.set(list, false) }
        runCurrent()
        assertTrue(requests.isEmpty())
        ready.complete("token")
        save.join()
        remove.join()
        assertEquals(listOf("/weapi/playlist/unsubscribe"), sent(), "已经不要的收藏不用再发")
    }

    @Test
    fun turningSyncOffWhileTheTokenIsFetchedSendsNothing() = runTest {
        signIn()
        token = { isOn = false; "token" }
        assertFalse(tap(true), "账号里什么都没变，界面不用重新去取")
        assertFalse(tap(false))
        assertTrue(requests.isEmpty())

        // 去首页取 __csrf 的时候才关掉
        signIn(csrf = null)
        isOn = true
        onHomePage = { isOn = false }
        tap(true)
        assertEquals(listOf("GET"), requests.map { it.method })
    }

    @Test
    fun tapsMadeWhileSyncIsOffAreNotSentLater() = runTest {
        signIn()
        val asked = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<String>()
        token = { asked.complete(Unit); ready.await() }
        val first = launch { tap(true) }
        asked.await()
        isOn = false
        val other = list.copy(id = "92")
        saved.setSaved(other, true)
        val second = launch { subscriptions.set(other, true) }
        runCurrent()
        isOn = true
        ready.complete("token")
        first.join()
        second.join()
        assertEquals(1, askedFor.size)
        assertTrue("\"91\"" in bodies.single())
    }

    @Test
    fun aQueuedSaveOfAnAccountThatLeftDoesNotFetchATokenFirst() = runTest {
        signIn()
        val asked = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<String>()
        token = { asked.complete(Unit); ready.await() }
        val first = launch { assertFailsWith<NeriException> { tap(true) } }
        asked.await()
        val other = list.copy(id = "92")
        saved.setSaved(other, true)
        val queued = CompletableDeferred<Unit>()
        onPinned = { queued.complete(Unit) }
        val second = launch { assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { subscriptions.set(other, true) }.kind) }
        queued.await()
        signIn("b")
        ready.complete("token")
        first.join()
        second.join()
        assertEquals(1, askedFor.size)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun anAlreadySavedPlaylistCountsAsSavedButNotAsRemoved() = runTest {
        signIn()
        answer = """{"code":501}"""
        assertTrue(tap(true))
        assertFailsWith<NeriException> { tap(false) }
        answer = "{}"
        assertEquals(ErrorKind.BAD_RESPONSE, assertFailsWith<NeriException> { tap(true) }.kind)
        answer = """{"code":405,"message":"操作过于频繁"}"""
        assertEquals(ErrorKind.RATE_LIMITED, assertFailsWith<NeriException> { tap(false) }.kind)
    }

    @Test
    fun anotherAccountIsNeverChanged() = runTest {
        signIn()
        token = { signIn("b"); "token" }
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { tap(true) }.kind)
        assertTrue(requests.isEmpty())

        // 去首页取 __csrf 的时候换了账号
        signIn("c", csrf = null)
        onHomePage = { signIn("d") }
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { tap(false) }.kind)
        assertEquals(listOf("GET"), requests.map { it.method })
    }

    @Test
    fun onlyNeteasePlaylistsOfASignedInAccountAreSent() = runTest {
        assertFalse(tap(true))
        signIn()
        for (other in listOf(list.copy(kind = CollectionKind.ALBUM), list.copy(platform = Platform.BILIBILI), list.copy(id = "x"))) {
            assertFalse(subscriptions.set(other, false))
        }
        assertTrue(requests.isEmpty())

        // 排行榜就是歌单，在媒体库里取消时已经认不出它是排行榜
        val chart = list.copy(id = "93", kind = CollectionKind.CHART)
        saved.setSaved(chart, true)
        assertTrue(chart.key in saved.saved().map { it.key }, "the chart page has to find it again")
        assertTrue(subscriptions.set(chart, true))
        assertEquals(listOf("/weapi/playlist/subscribe"), sent())
    }
}
