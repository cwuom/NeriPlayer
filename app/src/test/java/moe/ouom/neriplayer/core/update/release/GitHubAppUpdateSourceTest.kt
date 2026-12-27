package moe.ouom.neriplayer.core.update.release

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.core.update.route.GitHubAccess
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.network.proxy.GitHubProxy
import okhttp3.OkHttpClient
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class GitHubAppUpdateSourceTest {
    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private var routes: Map<String, MockResponse> = emptyMap()

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return routes[request.url.encodedPath + (request.url.encodedQuery?.let { "?$it" } ?: "")]
                    ?: MockResponse(code = 404)
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun `release channel reads the latest release, its metadata and delta manifest`() = runTest {
        routes = mapOf(
            "/repos/cwuom/NeriPlayer/releases/latest" to json(release("NeriPlayer-bbbb", withManifest = true)),
            "/assets/build-metadata.json" to json(METADATA),
            "/assets/delta-manifest.json" to json("""{"build_uuid":"uuid","patches":[]}""")
        )

        val snapshot = source().fetch(AppUpdateChannel.Release)

        assertEquals("NeriPlayer-bbbb", snapshot.release.tagName)
        assertEquals(1_795_851_152_393L, snapshot.metadata.buildTimestamp)
        assertEquals("uuid", snapshot.deltaManifest?.buildUuid)
        assertFalse(snapshot.release.relayed)
        val apiRequest = requests.first()
        assertEquals("application/vnd.github+json", apiRequest.headers["Accept"])
        assertTrue(apiRequest.headers["User-Agent"].orEmpty().startsWith("NeriPlayer/"))
    }

    @Test
    fun `nightly and ci channels use the release list and the rolling ci tag`() = runTest {
        routes = mapOf(
            "/repos/cwuom/NeriPlayer/releases?per_page=20" to json(
                "[${release("NeriPlayer-aaaa")},${release("nightly-cccc")}]"
            ),
            "/repos/cwuom/NeriPlayer/releases/tags/ci-build" to json(release("ci-build")),
            "/assets/build-metadata.json" to json(METADATA)
        )

        assertEquals("nightly-cccc", source().fetch(AppUpdateChannel.Nightly).release.tagName)
        val ci = source().fetch(AppUpdateChannel.Ci)
        assertEquals("ci-build", ci.release.tagName)
        assertNull(ci.deltaManifest)
    }

    @Test
    fun `missing release, rate limit and broken metadata map to distinct errors`() = runTest {
        assertError(AppUpdateError.NoRelease, AppUpdateChannel.Ci)

        routes = mapOf(
            "/repos/cwuom/NeriPlayer/releases/latest" to MockResponse.Builder().code(403)
                .addHeader("x-ratelimit-remaining", "0").build()
        )
        assertError(AppUpdateError.RateLimited, AppUpdateChannel.Release)

        routes = mapOf(
            "/repos/cwuom/NeriPlayer/releases/latest" to json(release("NeriPlayer-bbbb")),
            "/assets/build-metadata.json" to json("""{"build_uuid": 3}""")
        )
        assertError(AppUpdateError.InvalidMetadata, AppUpdateChannel.Release)

        routes = mapOf("/repos/cwuom/NeriPlayer/releases/latest" to MockResponse(code = 502))
        assertError(AppUpdateError.Network, AppUpdateChannel.Release)
    }

    @Test
    fun `latest master CI run skips runs whose APK artifact expired`() = runTest {
        val runs = """{"workflow_runs":[${run(2, "bbbb")},${run(1, "aaaa")}]}"""
        routes = mapOf(
            "/repos/cwuom/NeriPlayer/actions/workflows/android_ci.yml/runs?branch=master&event=push&status=success&per_page=3" to json(runs),
            "/repos/cwuom/NeriPlayer/actions/runs/2/artifacts" to json("""{"artifacts":[{"name":"neri-apk","expired":true}]}"""),
            "/repos/cwuom/NeriPlayer/actions/runs/1/artifacts" to json("""{"artifacts":[{"name":"gradle-test-reports"},{"name":"neri-apk","expired":false}]}""")
        )

        assertEquals("aaaa", source().latestSuccessfulRun()?.headSha)
    }

    @Test
    fun `unreadable delta manifest falls back to full packages`() = runTest {
        routes = mapOf(
            "/repos/cwuom/NeriPlayer/releases/latest" to json(release("NeriPlayer-bbbb", withManifest = true)),
            "/assets/build-metadata.json" to json(METADATA),
            "/assets/delta-manifest.json" to MockResponse(code = 500)
        )

        assertNull(source().fetch(AppUpdateChannel.Release).deltaManifest)
    }

    @Test
    fun `files come through the api when github itself does not answer`() = runTest {
        routes = mapOf(
            "/repos/cwuom/NeriPlayer/releases/latest" to json(release("NeriPlayer-bbbb", withManifest = true)),
            "/assets/build-metadata.json" to MockResponse(code = 502),
            "/repos/cwuom/NeriPlayer/releases/assets/7" to json(METADATA)
        )

        val snapshot = source().fetch(AppUpdateChannel.Release)

        assertEquals("uuid", snapshot.metadata.buildUuid)
        val asset = requests.single { it.url.encodedPath.endsWith("/releases/assets/7") }
        assertEquals("application/octet-stream", asset.headers["Accept"])
        assertEquals(
            server.url("/repos/cwuom/NeriPlayer/releases/assets/7").toString(),
            snapshot.release.asset("build-metadata.json")?.apiUrl
        )
    }

    @Test
    fun `a secondary rate limit is not a connection problem`() = runTest {
        routes = mapOf(
            "/repos/cwuom/NeriPlayer/releases/latest" to MockResponse.Builder().code(403).addHeader("Retry-After", "60").build()
        )
        assertError(AppUpdateError.RateLimited, AppUpdateChannel.Release)

        val reason = MockResponse.Builder().code(403).body("""{"message":"You have exceeded a secondary rate limit."}""").build()
        routes = mapOf("/repos/cwuom/NeriPlayer/releases/latest" to reason)
        assertError(AppUpdateError.RateLimited, AppUpdateChannel.Release)

        routes = mapOf("/repos/cwuom/NeriPlayer/releases/latest" to MockResponse(code = 403))
        assertError(AppUpdateError.Network, AppUpdateChannel.Release)
    }

    @Test
    fun `build metadata replaced during the check is not a connection problem`() = runTest {
        routes = mapOf("/repos/cwuom/NeriPlayer/releases/latest" to json(release("NeriPlayer-bbbb")))
        assertError(AppUpdateError.InvalidMetadata, AppUpdateChannel.Release)
    }

    @Test
    fun `a proxy serves the release when GitHub is blocked and cannot point elsewhere`() = runTest {
        val web = "https://github.com/cwuom/NeriPlayer/releases"
        val body = """{"tag_name":"NeriPlayer-bbbb","body":"notes","html_url":"https://evil.example/","assets":[
            {"id":7,"name":"build-metadata.json","browser_download_url":"https://mirror.example/$web/download/t/build-metadata.json"},
            {"id":8,"name":"a.apk","browser_download_url":"https://evil.example/a.apk"}]}"""
        routes = mapOf(
            "/repos/cwuom/NeriPlayer/releases/latest" to MockResponse(code = 429),
            "/proxy/${server.url("/repos/cwuom/NeriPlayer/releases/latest")}" to json(body),
            "/proxy/$web/download/t/build-metadata.json" to json(METADATA)
        )

        val release = source(proxied = true).fetch(AppUpdateChannel.Release).release

        assertTrue(release.relayed)
        assertEquals("$web/tag/NeriPlayer-bbbb", release.htmlUrl)
        assertEquals(listOf("build-metadata.json"), release.assets.map { it.name })
        assertEquals("$web/download/t/build-metadata.json", release.assets.single().downloadUrl)
    }

    @Test
    fun `a proxy page that is not found does not mean there is no release`() = runTest {
        val latest = "/repos/cwuom/NeriPlayer/releases/latest"
        val html = MockResponse.Builder().code(404).addHeader("Content-Type", "text/html").body("<html>").build()
        routes = mapOf(latest to MockResponse(code = 502), "/proxy/${server.url(latest)}" to html)
        assertError(AppUpdateError.ProxyUnreachable, AppUpdateChannel.Release, proxied = true)

        val missing = MockResponse.Builder().code(404).addHeader("Content-Type", "application/json; charset=utf-8").body("{}").build()
        routes = mapOf(latest to MockResponse(code = 502), "/proxy/${server.url(latest)}" to missing)
        assertError(AppUpdateError.NoRelease, AppUpdateChannel.Release, proxied = true)
    }

    @Test
    fun `metadata a proxy changed is dropped in favour of GitHub's own copy`() = runTest {
        val web = server.url("/assets/build-metadata.json")
        val digest = METADATA.encodeUtf8().sha256().hex()
        val body = release("NeriPlayer-bbbb").replace("\"size\":10", "\"size\":10,\"digest\":\"sha256:$digest\"")
        routes = mapOf(
            "/repos/cwuom/NeriPlayer/releases/latest" to json(body),
            "/proxy/$web" to json(METADATA.replace("1795851152393", "9995851152393")),
            "/assets/build-metadata.json" to json(METADATA)
        )

        assertEquals(1_795_851_152_393L, source(proxied = true).fetch(AppUpdateChannel.Release).metadata.buildTimestamp)
        assertEquals(listOf("/proxy/$web", "/assets/build-metadata.json"), requests.drop(1).map { it.url.encodedPath })
    }

    @Test
    fun `without a digest from GitHub a proxy's copy is not used`() = runTest {
        val web = server.url("/assets/build-metadata.json")
        routes = mapOf(
            "/repos/cwuom/NeriPlayer/releases/latest" to json(release("NeriPlayer-bbbb")),
            "/proxy/$web" to json(METADATA.replace("1795851152393", "0")),
            "/assets/build-metadata.json" to json(METADATA)
        )

        assertEquals(1_795_851_152_393L, source(proxied = true).fetch(AppUpdateChannel.Release).metadata.buildTimestamp)

        // GitHub 的文件地址也不通时是网络问题，不能说成校验失败
        routes = routes + listOf("/assets/build-metadata.json", "/repos/cwuom/NeriPlayer/releases/assets/7")
            .associateWith { MockResponse(code = 502) }
        assertError(AppUpdateError.Network, AppUpdateChannel.Release, proxied = true)
        assertTrue(requests.none { it.url.encodedPath.startsWith("/proxy/") })
    }

    private suspend fun assertError(expected: AppUpdateError, channel: AppUpdateChannel, proxied: Boolean = false) {
        try {
            source(proxied).fetch(channel)
            fail("Expected $expected")
        } catch (error: AppUpdateException) {
            assertEquals(expected, error.error)
        }
    }

    private fun source(proxied: Boolean = false): GitHubAppUpdateSource {
        val proxies = if (proxied) listOf(GitHubProxy(server.url("/proxy/"))) else emptyList()
        return GitHubAppUpdateSource(client, "NeriPlayer/test", apiBase = server.url("/"), access = GitHubAccess { proxies })
    }

    private fun release(tag: String, withManifest: Boolean = false): String {
        val assets = buildList {
            add(asset("build-metadata.json"))
            if (withManifest) add(asset("delta-manifest.json"))
        }
        return """{"tag_name":"$tag","name":"$tag","body":"notes","html_url":"https://github.com/x",
            "draft":false,"prerelease":${tag != "NeriPlayer-bbbb"},"assets":[${assets.joinToString(",")}]}"""
    }

    private fun run(id: Long, sha: String) =
        """{"id":$id,"head_sha":"$sha","run_number":$id,"run_started_at":"2026-11-29T02:42:19Z",
            "created_at":"2026-11-29T02:42:00Z","html_url":"https://github.com/runs/$id","display_title":"t"}"""

    private fun asset(name: String) =
        """{"name":"$name","browser_download_url":"${server.url("/assets/$name")}","size":10,"id":${if (name == "build-metadata.json") 7 else 0}}"""

    private fun json(body: String) = MockResponse.Builder().code(200)
        .addHeader("Content-Type", "application/json").body(body).build()

    private companion object {
        const val METADATA = """{"build_uuid":"uuid","build_timestamp":1795851152393,
            "build_version":"91b1379e.11281532","target_sha":"91b1379e","unknown":true,
            "artifacts":[{"name":"a.apk","abi":"arm64-v8a","abis":["arm64-v8a"],"size":10,"sha256":"00"}]}"""
    }
}
