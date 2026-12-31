package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.engine.account.PastedLogin
import moe.ouom.neriplayer.engine.youtube.YouTubeLogin
import moe.ouom.neriplayer.kmp.app.AccountInfo
import moe.ouom.neriplayer.kmp.app.BiliQrSource
import moe.ouom.neriplayer.kmp.app.NeteasePhoneSignIn
import moe.ouom.neriplayer.kmp.app.NeteaseQrSource
import moe.ouom.neriplayer.kmp.app.PhoneSignInStep
import moe.ouom.neriplayer.kmp.app.QrSignIn
import moe.ouom.neriplayer.kmp.app.QrSource
import moe.ouom.neriplayer.kmp.app.QrState
import moe.ouom.neriplayer.kmp.app.QrStep
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.youtube.YouTubeAccount
import moe.ouom.neriplayer.kmp.youtube.YouTubeApi
import moe.ouom.neriplayer.kmp.youtube.YouTubeCatalog

private class ScriptedHttp(private val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
    val requests = mutableListOf<HttpRequest>()

    override suspend fun execute(request: HttpRequest): HttpResponse {
        requests += request
        return answer(request)
    }

    fun last(part: String) = requests.last { part in it.url }
    fun count(part: String) = requests.count { part in it.url }
}

private fun reply(text: String, cookies: Map<String, String> = emptyMap(), headers: Map<String, String> = emptyMap(), status: Int = 200) =
    HttpResponse(status, headers, cookies, text.encodeToByteArray())

@OptIn(ExperimentalCoroutinesApi::class)
class SignInTest {
    private val seen = mutableListOf<QrState>()
    private var signedIn: Map<String, String>? = null
    private val step get() = seen.last().step

    private fun TestScope.begin(source: QrSource, signIn: suspend (Map<String, String>) -> AccountInfo = { signedIn = it; AccountInfo("1", "小音") }): QrSignIn {
        val session = QrSignIn(backgroundScope, source, signIn)
        session.observe { seen += it }
        session.start()
        runCurrent()
        return session
    }

    // region 手机号

    @Test
    fun aTextedCodeSignsIn() = runTest {
        val http = ScriptedHttp { request ->
            if ("captcha/sent" in request.url) reply("""{"code":200}""")
            else reply("""{"code":200,"account":{"id":1}}""", mapOf("MUSIC_U" to "secret", "__csrf" to "c"))
        }
        var before = -1
        val phone = NeteasePhoneSignIn(http) {
            before = http.requests.size
            { signedIn = it; AccountInfo("1", "小音") }
        }
        assertEquals(PhoneSignInStep.BAD_NUMBER, phone.sendCode("86", "1380013800").step)
        assertEquals(0, http.requests.size)
        assertEquals(PhoneSignInStep.CODE_SENT, phone.sendCode("", "138 0013 8000").step)
        val answer = phone.signInWithCode("86", "13800138000", "1234")
        assertEquals(PhoneSignInStep.DONE, answer.step)
        assertEquals("小音", answer.account?.name)
        assertEquals(mapOf("MUSIC_U" to "secret", "__csrf" to "c"), signedIn)
        // 验证码还没发给平台就排好了先后，等的时候取消才来得及
        assertEquals(1 to 2, before to http.requests.size)
        // 号码、验证码和密码都在加密后的表单里，不会原样出现
        assertTrue(http.requests.none { "13800138000" in it.url || "13800138000" in it.body!!.decodeToString() })
    }

    @Test
    fun refusedPhoneSignInsSayWhy() = runTest {
        var answer = """{"code":503,"message":"验证码错误"}"""
        val phone = NeteasePhoneSignIn(ScriptedHttp { reply(answer, mapOf("MUSIC_U" to "left-over")) }) { { signedIn = it; AccountInfo("1", "小音") } }
        val wrong = phone.signInWithPassword("86", "13800138000", "secret")
        assertEquals(PhoneSignInStep.REJECTED to "验证码错误", wrong.step to wrong.message)
        answer = """{"code":-462,"data":{"blockText":"请验证"}}"""
        assertEquals(PhoneSignInStep.NETWORK_BLOCKED, phone.sendCode("86", "13800138000").step)
        answer = """{"code":8821,"message":"需要行为验证码验证"}"""
        assertEquals(PhoneSignInStep.NEEDS_VERIFICATION, phone.signInWithCode("86", "13800138000", "1234").step)
        answer = """{"code":200}"""
        phone.signInWithCode("86", "13800138000", "1234")
        // 前几次失败时下发的凭据不能混进来
        assertEquals(mapOf("MUSIC_U" to "left-over"), signedIn)
    }

    // endregion

    // region 扫码

    @Test
    fun aNeteaseCodeGoesFromWaitingToSignedIn() = runTest {
        var status = 801
        val http = ScriptedHttp { request ->
            if ("unikey" in request.url) reply("""{"code":200,"unikey":"key-1"}""", mapOf("NMTID" to "n"))
            else reply("""{"code":$status}""", if (status == 803) mapOf("MUSIC_U" to "secret", "__csrf" to "c") else emptyMap())
        }
        begin(NeteaseQrSource(http))
        assertEquals("https://music.163.com/login?codekey=key-1", seen.last().content)
        assertEquals(QrStep.WAITING, step)
        advanceTimeBy(2_000)
        status = 802
        advanceTimeBy(2_000)
        assertEquals(QrStep.SCANNED, step)
        assertNotNull(seen.last().content)
        status = 803
        advanceTimeBy(2_000)
        assertEquals(QrStep.DONE, step)
        assertEquals("小音", seen.last().account?.name)
        // 设备信息只用来扫码，不能跟着账号存下来
        assertEquals(mapOf("NMTID" to "n", "MUSIC_U" to "secret", "__csrf" to "c"), signedIn)
        val calls = http.count("client/login")
        advanceTimeBy(10_000)
        assertEquals(calls, http.count("client/login"))
        // 取码和查状态必须自报同一台设备
        fun device(request: HttpRequest) = Regex("deviceId=([0-9A-F]+)").find(request.headers.getValue("Cookie"))?.groupValues?.get(1)
        assertEquals(1, http.requests.map(::device).toSet().size)
        assertEquals(52, device(http.requests.first())?.length)
    }

    @Test
    fun theCredentialMayOnlyBeInAHeader() = runTest {
        begin(NeteaseQrSource(ScriptedHttp { if ("unikey" in it.url) reply("""{"code":200,"unikey":"k"}""") else reply("""{"code":803}""", headers = mapOf("x-refresh-token" to "late")) }))
        advanceTimeBy(2_000)
        assertEquals("late", signedIn?.get("MUSIC_U"))
    }

    @Test
    fun expiredCodesAreReplacedAFewTimesAndThenWaitForTheUser() = runTest {
        val http = ScriptedHttp {
            if ("generate" in it.url) reply("""{"code":0,"data":{"qrcode_key":"k","url":"https://scan"}}""")
            else reply("""{"code":0,"data":{"code":86038}}""")
        }
        val session = begin(BiliQrSource(http))
        assertFalse(seen.last().isReplacement)
        advanceTimeBy(1_600)
        assertTrue(seen.last().isReplacement)
        advanceTimeBy(60_000)
        assertEquals(QrStep.EXPIRED, step)
        assertEquals(4, http.count("generate"))
        session.start()
        runCurrent()
        assertEquals(QrStep.WAITING, step)
        session.close()
        val calls = http.requests.size
        advanceTimeBy(60_000)
        assertEquals(calls, http.requests.size)
    }

    @Test
    fun aShakyNetworkKeepsTheSameCode() = runTest {
        var isDown = true
        val http = ScriptedHttp {
            when {
                "generate" in it.url -> reply("""{"code":0,"data":{"qrcode_key":"k","url":"https://scan"}}""")
                isDown -> throw NeriException(ErrorKind.OFFLINE, "down")
                else -> reply("""{"code":0,"data":{"code":0}}""", mapOf("SESSDATA" to "s", "bili_jct" to "j"))
            }
        }
        begin(BiliQrSource(http))
        advanceTimeBy(6_000)
        assertTrue(seen.last().isRetrying)
        assertEquals("https://scan", seen.last().content)
        isDown = false
        advanceTimeBy(6_000)
        assertEquals(QrStep.DONE, step)
        assertEquals(1, http.count("generate"))
        assertEquals(mapOf("SESSDATA" to "s", "bili_jct" to "j"), signedIn)
    }

    @Test
    fun aRefusalStopsAndAConfirmedLoginSurvivesARetry() = runTest {
        begin(NeteaseQrSource(ScriptedHttp { if ("unikey" in it.url) reply("""{"code":200,"unikey":"k"}""") else reply("""{"code":-462,"message":"verify"}""") }))
        advanceTimeBy(2_000)
        assertEquals(QrStep.REJECTED, step)

        var attempts = 0
        val http = ScriptedHttp { if ("generate" in it.url) reply("""{"code":0,"data":{"qrcode_key":"k","url":"u"}}""") else reply("""{"code":0,"data":{"code":0}}""", mapOf("SESSDATA" to "s")) }
        val session = begin(BiliQrSource(http)) { if (++attempts == 1) throw NeriException(ErrorKind.TIMEOUT, "slow") else AccountInfo("2", "阿理") }
        advanceTimeBy(2_000)
        assertEquals(ErrorKind.TIMEOUT, seen.last().failure)
        session.start()
        runCurrent()
        assertEquals(QrStep.DONE, step)
        assertEquals(1, http.count("generate"))
    }

    // endregion

    @Test
    fun pastedTextComesInSeveralShapes() {
        val expected = mapOf("MUSIC_U" to "a=b", "__csrf" to "c")
        assertEquals(expected, PastedLogin.read(" MUSIC_U=a=b; __csrf=c ")?.cookies)
        assertEquals(expected, PastedLogin.read("MUSIC_U=a=b\n__csrf=c")?.cookies)
        assertEquals(expected, PastedLogin.read("Host: music.163.com\r\nCookie: MUSIC_U=a=b; __csrf=c\r\nUser-Agent: Test/1")?.cookies)
        assertEquals(expected, PastedLogin.read("""[{"name":"MUSIC_U","value":"a=b","domain":".163.com"},{"name":"__csrf","value":"c"},{"name":"x","value":""}]""")?.cookies)
        assertEquals(expected, PastedLogin.read("""{"MUSIC_U":"a=b","__csrf":"c"}""")?.cookies)
        assertNull(PastedLogin.read("随便一句话"))
        assertNull(PastedLogin.read("[1,2"))
        val headers = assertNotNull(PastedLogin.read("cookie: SAPISID=s\nx-goog-authuser: 2\nuser-agent: Test/1"))
        assertEquals("2" to "Test/1", headers.authUser to headers.userAgent)
    }

    // region YouTube

    private val cookies = mapOf(
        "SAPISID" to "sap", "APISID" to "ap", "SID" to "sid", "HSID" to "h", "SSID" to "ss", "__Secure-3PSID" to "3p", "__Secure-3PAPISID" to "sap",
        "__Secure-3PSIDTS" to "old", "SOMETHING_ELSE" to "x"
    )
    private var now = 1_790_000_000_000L
    private var saved: String? = null
    private var isGuest = false
    private var isStale = false
    private var renewStatus = 200
    private val http = ScriptedHttp { request ->
        val signedOut = """"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"${if (isStale) 0 else 1}"}]}]}"""
        when {
            "RotateCookies" in request.url -> {
                if (renewStatus == 200) isStale = false
                reply(""")]}'[["identity.hfcr",300],["di",1]]""", if (renewStatus == 200) mapOf("__Secure-3PSIDTS" to "new-$now", "NID" to "n") else emptyMap(), status = renewStatus)
            }
            request.url.endsWith(".com/") -> reply(
                """<script>ytcfg.set({"LOGGED_IN":${!isGuest},"INNERTUBE_API_KEY":"k","INNERTUBE_CLIENT_VERSION":"1.20990101.01.00","VISITOR_DATA":"visitor","SESSION_INDEX":"1","USER_SESSION_ID":"us"});</script>"""
            )
            "account_menu" in request.url -> reply(
                """{"actions":[{"openPopupAction":{"popup":{"multiPageMenuRenderer":{"header":{"activeAccountHeaderRenderer":{"accountName":{"runs":[{"text":"小音"}]},"accountPhoto":{"thumbnails":[{"url":"//yt3.example/a.jpg"}]}}}}}}}]}"""
            )
            else -> reply("{$signedOut}", mapOf("SIDCC" to "cc"))
        }
    }
    private val api = YouTubeApi(http)
    private val account = YouTubeAccount(http, api, { now }) { saved = it }.also { api.session = it }

    private fun candidate(cookies: Map<String, String> = this.cookies) = YouTubeLogin(cookies, "", "Mozilla/5.0 (iPhone) Mobile Safari", now)
    private suspend fun library() = api.music("browse", personal = true) { put("browseId", "FEmusic_liked_playlists") }

    @Test
    fun youtubeConfirmsTheLoginBeforeKeepingIt() = runTest {
        assertEquals(ErrorKind.BAD_CREDENTIALS, assertFailsWith<NeriException> { account.signIn(candidate(mapOf("PREF" to "x"))) }.kind)
        isGuest = true
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { account.signIn(candidate()) }.kind)
        assertNull(saved)
        assertNull(account.pass(renew = false))
        isGuest = false
        assertEquals("小音" to "https://yt3.example/a.jpg", account.signIn(candidate()))
        val menu = http.last("account_menu").headers
        assertTrue(menu.getValue("Authorization").startsWith("SAPISIDHASH "), menu["Authorization"])
        assertEquals("1", menu["X-Goog-AuthUser"])
        // 手机版的标识会让网页换一套接口
        assertFalse("iPhone" in menu.getValue("User-Agent"))
        assertTrue("SID=sid" in menu.getValue("Cookie") && "SOMETHING_ELSE" !in menu.getValue("Cookie"))
    }

    @Test
    fun theSessionIsRenewedOnScheduleAndSurvivesARestart() = runTest {
        account.signIn(candidate())
        library()
        assertEquals(1, http.count("RotateCookies"))
        assertTrue("__Secure-3PSIDTS=new-$now" in http.last("browse").headers.getValue("Cookie"))
        val body = http.last("browse").body?.decodeToString().orEmpty()
        assertTrue("\"visitorData\":\"visitor\"" in body, body)
        now += 299_000
        library()
        assertEquals(1, http.count("RotateCookies"))
        now += 2_000
        library()
        assertEquals(2, http.count("RotateCookies"))
        val stored = assertNotNull(saved)
        assertTrue("SIDCC" in stored && "new-$now" in stored && "NID" !in stored)

        val api = YouTubeApi(http)
        val restored = YouTubeAccount(http, api, { now }) { saved = it }.also { api.session = it }
        restored.restore { stored }
        assertTrue("__Secure-3PSIDTS=new-$now" in assertNotNull(restored.pass(renew = false)).headers.getValue("Cookie"))
        restored.signOut()
        assertNull(saved)
        assertNull(restored.pass(renew = false))
    }

    @Test
    fun aGuestAnswerIsRetriedOnceAndThenReported() = runTest {
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { library() }.kind)
        account.signIn(candidate())
        library()
        isStale = true
        now += 20_000
        library()
        assertEquals(2, http.count("RotateCookies"))
        isStale = true
        renewStatus = 401
        now += 20_000
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { library() }.kind)
        // 公开内容不受影响
        api.music("browse") { put("browseId", "FEmusic_home") }
        // 平台一直拒绝时不会每个请求都再去问一次
        repeat(5) { runCatching { library() }; now += 61_000 }
        val calls = http.count("RotateCookies")
        repeat(5) { runCatching { library() } }
        assertTrue(http.count("RotateCookies") - calls <= 1)
    }

    @Test
    fun theHomeFeedBecomesShelves() = runTest {
        fun card(title: String, id: String, type: String) =
            """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"$title"}]},"subtitle":{"runs":[{"text":"说明"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"$type"}}}}}}"""
        val shelf = """{"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"为你推荐"}]}}},"contents":[${card("歌单", "VLPL1", "MUSIC_PAGE_TYPE_PLAYLIST")},${card("专辑", "MPREb_1", "MUSIC_PAGE_TYPE_ALBUM")},${card("歌手", "UC1", "MUSIC_PAGE_TYPE_ARTIST")}]}}"""
        val page = """{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[$shelf],"continuations":[{"nextContinuationData":{"continuation":"more"}}]}}}}]}}}"""
        val feed = YouTubeCatalog(YouTubeApi(FakeHttp { page })).home(null)
        assertEquals("more", feed.next)
        assertEquals("为你推荐", feed.sections.single().title)
        assertNull(feed.notice)
        val refusal = """{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"messageRenderer":{"text":{"runs":[{"text":"这里不开放"}]}}}]}}]}}}}]}}}"""
        assertEquals("这里不开放", YouTubeCatalog(YouTubeApi(FakeHttp { refusal })).home(null).notice)
        assertEquals(listOf("PLAYLIST VLPL1 PL1", "ALBUM MPREb_1 ", "ARTIST UC1 "), feed.sections.single().collections.map { "${it.kind} ${it.id} ${it.ownerId}" })
    }

    // endregion
}
