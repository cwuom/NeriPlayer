package moe.ouom.neriplayer.core.update.release

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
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

    private suspend fun assertError(expected: AppUpdateError, channel: AppUpdateChannel) {
        try {
            source().fetch(channel)
            fail("Expected $expected")
        } catch (error: AppUpdateException) {
            assertEquals(expected, error.error)
        }
    }

    private fun source() = GitHubAppUpdateSource(client, "NeriPlayer/test", apiBase = server.url("/"))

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
        """{"name":"$name","browser_download_url":"${server.url("/assets/$name")}","size":10}"""

    private fun json(body: String) = MockResponse.Builder().code(200)
        .addHeader("Content-Type", "application/json").body(body).build()

    private companion object {
        const val METADATA = """{"build_uuid":"uuid","build_timestamp":1795851152393,
            "build_version":"91b1379e.11281532","target_sha":"91b1379e","unknown":true,
            "artifacts":[{"name":"a.apk","abi":"arm64-v8a","abis":["arm64-v8a"],"size":10,"sha256":"00"}]}"""
    }
}
