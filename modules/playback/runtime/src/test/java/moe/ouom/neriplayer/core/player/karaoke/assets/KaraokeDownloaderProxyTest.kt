package moe.ouom.neriplayer.core.player.karaoke.assets

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.network.proxy.GitHubProxy
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 开启 GitHub 代理后怎样取模型；/a/ 和 /b/ 是两个代理，其余地址当作 GitHub */
class KaraokeDownloaderProxyTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<String>()
    private val answers = HashMap<String, (RecordedRequest) -> MockResponse>()
    private val weights = ByteArray(700_000) { (it * 31).toByte() }
    private val remote by lazy { KaraokeRemoteFile("m.pte", weights.size.toLong(), sha256Of(weights)) }
    private val part by lazy { File(folder.root, "m.part") }
    private val proxies by lazy { MutableStateFlow(listOf(proxy("a"), proxy("b"))) }
    private val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
    private val downloader by lazy { KaraokeDownloader(client, proxies) }

    @Before
    fun setUp() {
        listOf("a", "b", GITHUB).forEach { answers[it] = ::weightsFrom }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val source = request.url.pathSegments.first().takeIf { it.length == 1 } ?: GITHUB
                requests += listOfNotNull(source, request.headers["Range"]).joinToString(" ")
                return answers.getValue(source)(request)
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        client.dispatcher.cancelAll()
        server.close()
    }

    @Test
    fun `without a proxy only GitHub is asked`() {
        proxies.value = emptyList()

        download()

        assertEquals(listOf(GITHUB), requests)
    }

    @Test
    fun `the route that worked is used first for the next file`() {
        answers["a"] = { MockResponse(code = 502) }

        repeat(2) {
            part.delete()
            download()
        }

        assertEquals(listOf("a", "b", "b"), requests)
    }

    @Test
    fun `a proxy turned on after downloading directly comes first`() {
        proxies.value = emptyList()
        download()
        proxies.value = listOf(proxy("a"))
        part.delete()

        download()

        assertEquals(listOf(GITHUB, "a"), requests)
    }

    @Test
    fun `an error page never replaces what is already downloaded`() {
        part.writeBytes(weights.copyOf(300_000))
        answers["a"] = { MockResponse(body = "<html>quota exceeded</html>") }

        download()

        assertEquals(listOf("a bytes=300000-", "b bytes=300000-"), requests)
    }

    @Test
    fun `a page sent without its length is left out as well`() {
        part.writeBytes(weights.copyOf(300_000))
        answers["a"] = { MockResponse.Builder().code(206).chunkedBody("<html>timed out</html>", 8).build() }
        answers["b"] = { MockResponse.Builder().chunkedBody("<html>quota exceeded</html>", 8).build() }

        download()

        assertEquals(listOf("a bytes=300000-", "b bytes=300000-", "$GITHUB bytes=300000-"), requests)
    }

    @Test
    fun `a proxy that answers with too much does not cost what is already downloaded`() {
        part.writeBytes(weights.copyOf(300_000))
        // 说是接着给，其实又从头给了一遍，而且没有说明长度
        answers["a"] = { MockResponse.Builder().code(206).chunkedBody(Buffer().write(weights), 64 * 1024).build() }

        download()

        assertEquals(listOf("a bytes=300000-", "b bytes=300000-"), requests)
    }

    @Test
    fun `a proxy that cannot resume does not cost what is already downloaded`() {
        part.writeBytes(weights.copyOf(300_000))
        val seen = ArrayList<Long>()
        answers["a"] = {
            MockResponse.Builder().body(Buffer().write(weights)).onResponseBody(SocketEffect.ShutdownConnection).build()
        }
        answers["b"] = { MockResponse.Builder().body(Buffer().write(weights)).build() }

        download(seen::add)

        assertEquals(listOf("a", "b"), requests.map { it.substringBefore(' ') })
        assertEquals(true, seen.all { it >= 300_000L })
    }

    @Test
    fun `a wrong beginning left by a proxy does not spoil the download from GitHub`() {
        part.writeBytes(ByteArray(300_000))
        proxies.value = emptyList()

        download()

        assertEquals(listOf("$GITHUB bytes=300000-", GITHUB), requests)
    }

    @Test
    fun `changed content from a proxy is thrown away and the file fetched again`() {
        val changed = weights.copyOf().also { it[5] = 0 }
        answers["a"] = { MockResponse.Builder().body(Buffer().write(changed)).build() }

        download()

        assertEquals(listOf("a", "b"), requests)
    }

    @Test
    fun `turning the proxy off in the middle continues directly from GitHub`() {
        answers["a"] = { halfThenStall() }

        runBlocking {
            withTimeout(20_000) {
                downloader.download(url("m.pte"), remote, part) { if (it > 0L) proxies.value = emptyList() }
            }
        }

        assertArrayEquals(weights, part.readBytes())
        // 第二个代理也已经关掉，不能再用
        assertEquals(listOf("a", GITHUB), requests.map { it.substringBefore(' ') })
        assertEquals(true, requests.last().startsWith("$GITHUB bytes="))
    }

    @Test
    fun `a proxy turned off and on again is used again`() {
        proxies.value = listOf(proxy("a"))
        answers["a"] = { halfThenStall() }
        answers[GITHUB] = {
            answers["a"] = ::weightsFrom
            proxies.value = listOf(proxy("a"))
            MockResponse(code = 503)
        }

        runBlocking {
            withTimeout(20_000) {
                downloader.download(url("m.pte"), remote, part) { if (requests.size == 1 && it > 0L) proxies.value = emptyList() }
            }
        }

        assertArrayEquals(weights, part.readBytes())
        assertEquals(listOf("a", GITHUB, "a"), requests.map { it.substringBefore(' ') })
    }

    @Test
    fun `a proxy turned back on before its old request has ended is used again`() = runBlocking {
        val routes = ReleaseRoutes(proxies)
        proxies.value = listOf(proxy("a"))
        val used = mutableListOf<GitHubProxy?>()

        routes.firstWorking(url("m.pte")) { route ->
            used += route.proxy
            if (used.size == 1) {
                proxies.value = emptyList()
                routes.awaitWithdrawal(route)
                proxies.value = listOf(proxy("a"))
                throw KaraokeInstallException(KaraokeInstallFailure.NETWORK)
            }
        }

        assertEquals(listOf(proxy("a"), proxy("a")), used)
    }

    @Test
    fun `changing the proxy in the middle continues through the new one`() {
        proxies.value = listOf(proxy("a"))
        answers["a"] = { halfThenStall() }
        answers[GITHUB] = { MockResponse(code = 503) }

        runBlocking {
            withTimeout(20_000) {
                downloader.download(url("m.pte"), remote, part) { if (it > 0L) proxies.value = listOf(proxy("b")) }
            }
        }

        assertArrayEquals(weights, part.readBytes())
        assertEquals(listOf("a", "b"), requests.map { it.substringBefore(' ') })
    }

    @Test
    fun `a proxy turned on during a failing direct download is still tried`() {
        proxies.value = emptyList()
        answers[GITHUB] = {
            proxies.value = listOf(proxy("a"))
            MockResponse(code = 503)
        }

        download()

        assertEquals(listOf(GITHUB, "a"), requests)
    }

    @Test
    fun `when nothing works the reason is GitHub's, not the proxy's`() {
        answers["a"] = { MockResponse(code = 404) }
        answers["b"] = { MockResponse(body = "blocked") }
        answers[GITHUB] = { MockResponse(code = 503) }

        assertEquals(KaraokeInstallFailure.NETWORK, failureOf { download() })

        answers[GITHUB] = { MockResponse(code = 404) }
        assertEquals(KaraokeInstallFailure.NOT_PUBLISHED, failureOf { download() })
    }

    @Test
    fun `a full disk is not retried through another route`() {
        part.mkdirs()

        assertEquals(KaraokeInstallFailure.STORAGE, failureOf { download() })
        assertEquals(listOf("a"), requests.map { it.substringBefore(' ') })
    }

    @Test
    fun `a list of files from a proxy counts only when it matches the built in checksum`() {
        answers["a"] = { MockResponse(body = "forged") }
        answers["b"] = { MockResponse(body = "genuine") }

        assertEquals("genuine", manifest("genuine"))
        assertEquals(listOf("a", "b"), requests)

        // GitHub 上的已经换新时，代理给的都对不上，以 GitHub 为准
        answers[GITHUB] = { MockResponse(body = "newer") }
        assertEquals("newer", manifest("something else"))
    }

    private fun download(onProgress: (Long) -> Unit = {}) {
        runBlocking { downloader.download(url("m.pte"), remote, part, onProgress) }
        assertArrayEquals(weights, part.readBytes())
    }

    private fun manifest(expected: String): String =
        runBlocking { downloader.fetchText(url("list.json"), sha256Of(expected.toByteArray())) }

    private fun failureOf(block: () -> Unit): KaraokeInstallFailure =
        assertThrows(KaraokeInstallException::class.java) { block() }.failure

    private fun url(name: String) = server.url("/release/$name").toString()

    private fun proxy(name: String) = GitHubProxy(server.url("/$name/"))

    private fun weightsFrom(request: RecordedRequest): MockResponse {
        val from = request.headers["Range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
        return MockResponse.Builder()
            .code(if (from == null) 200 else 206)
            .body(Buffer().write(weights, from ?: 0, weights.size - (from ?: 0)))
            .build()
    }

    private fun halfThenStall(): MockResponse =
        MockResponse.Builder().body(Buffer().write(weights)).onResponseBody(SocketEffect.Stall).build()

    private companion object {
        const val GITHUB = "github"
    }
}
