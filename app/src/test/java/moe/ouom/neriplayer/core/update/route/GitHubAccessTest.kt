package moe.ouom.neriplayer.core.update.route

import java.io.IOException
import java.security.cert.CertificateNotYetValidException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.network.proxy.GitHubProxy
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GitHubAccessTest {
    private val first = GitHubProxy("https://first.example/".toHttpUrl())
    private val second = GitHubProxy("https://second.example/".toHttpUrl())
    private var proxies = emptyList<GitHubProxy>()
    private val access = GitHubAccess { proxies }
    private val tried = mutableListOf<GitHubEndpoint>()

    @Test
    fun `without proxies only GitHub's own addresses are used`() = runTest {
        assertError(AppUpdateError.Network) { file { throw IOException("reset") } }

        assertEquals(listOf("github.com", "api.github.com"), hosts())
        assertEquals(listOf(false, true), tried.map { it.isWorthWaiting })
        assertFalse(tried[0].throughApi)
        assertTrue(tried[1].throughApi)
        assertEquals("application/octet-stream", tried[1].request("test").build().header("Accept"))
    }

    @Test
    fun `files try the proxies first and the api asks GitHub first`() = runTest {
        proxies = listOf(first, second)

        assertError(AppUpdateError.ProxyUnreachable) { file { throw IOException("reset") } }
        assertEquals(listOf("first.example", "second.example", "github.com", "api.github.com"), hosts())

        tried.clear()
        assertError(AppUpdateError.ProxyUnreachable) {
            access.api(API.toHttpUrl()) { tried += it; throw IOException("reset") }
        }
        assertEquals(listOf("api.github.com", "first.example", "second.example"), hosts())
    }

    @Test
    fun `too many requests is not reported as an unreachable proxy`() = runTest {
        proxies = listOf(first, second)
        val limited = AppUpdateException(AppUpdateError.RateLimited)
        assertError(AppUpdateError.RateLimited) { file { throw if (it.throughApi) limited else IOException("reset") } }
        assertError(AppUpdateError.RateLimited) { file { throw if (it.proxy == second) limited else IOException("reset") } }
        // 网页地址先给出错误内容，接口再限流：该说的是限流，不看先后
        assertError(AppUpdateError.RateLimited) {
            file { throw if (it.throughApi) limited else AppUpdateException(AppUpdateError.Verification) }
        }
    }

    @Test
    fun `the address that worked is tried first for the next file`() = runTest {
        file { if (it.url.host == "github.com") throw IOException("blocked") else "metadata" }
        tried.clear()

        assertEquals("package", file { "package" })
        assertEquals(listOf("api.github.com"), hosts())

        // 走通过的线路后来也断了，刚开启的代理不能排在它后面
        assertError(AppUpdateError.Network) { file { throw IOException("reset") } }
        proxies = listOf(first)
        tried.clear()
        file { "package" }
        assertEquals(listOf("first.example"), hosts())
    }

    @Test
    fun `a full disk is final, a missing file is confirmed by the api`() = runTest {
        assertError(AppUpdateError.Storage) { file { throw AppUpdateException(AppUpdateError.Storage) } }
        assertEquals(listOf("github.com"), hosts())

        tried.clear()
        assertEquals("ok", file { if (it.throughApi) "ok" else throw AppUpdateException(AppUpdateError.NoRelease) })
        assertEquals(listOf("github.com", "api.github.com"), hosts())
    }

    @Test
    fun `a replaced file is reported as gone although its address answers`() = runTest {
        // 滚动发布：同名文件已换成新构建，按编号找旧文件则是 404
        assertError(AppUpdateError.NoRelease) {
            file { throw AppUpdateException(if (it.throughApi) AppUpdateError.NoRelease else AppUpdateError.Verification) }
        }
    }

    @Test
    fun `wrong content from github com is fetched again through the api`() = runTest {
        listOf(AppUpdateError.Verification, AppUpdateError.InvalidMetadata).forEach { wrong ->
            tried.clear()
            val result = GitHubAccess().file(FILE, ASSET) { endpoint ->
                tried += endpoint
                if (endpoint.throughApi) "ok" else throw AppUpdateException(wrong)
            }
            assertEquals("ok", result)
            assertEquals(listOf("github.com", "api.github.com"), hosts())

            assertError(wrong) { file { if (it.throughApi) throw IOException("reset") else throw AppUpdateException(wrong) } }
        }
    }

    @Test
    fun `a wrong answer from a proxy moves on, a full disk does not`() = runTest {
        proxies = listOf(first)
        listOf(AppUpdateError.NoRelease, AppUpdateError.Verification, AppUpdateError.InvalidMetadata).forEach { wrong ->
            tried.clear()
            // 换一个没有记忆的实例，保证每次都从代理开始
            val result = GitHubAccess { proxies }.file(FILE, ASSET) { endpoint ->
                tried += endpoint
                if (endpoint.isProxied) throw AppUpdateException(wrong) else "ok"
            }
            assertEquals("ok", result)
            assertEquals(listOf("first.example", "github.com"), hosts())
        }

        tried.clear()
        assertError(AppUpdateError.Storage) { file { throw AppUpdateException(AppUpdateError.Storage) } }
        assertEquals(1, tried.size)
    }

    @Test
    fun `a missing or altered file is reported even when GitHub stays unreachable`() = runTest {
        proxies = listOf(first)
        listOf(AppUpdateError.NoRelease, AppUpdateError.Verification).forEach { reported ->
            assertError(reported) {
                file { if (it.isProxied) throw AppUpdateException(reported) else throw IOException("blocked") }
            }
        }
    }

    @Test
    fun `one proxy not finding a file does not mean it was removed`() = runTest {
        proxies = listOf(first, second)
        assertError(AppUpdateError.ProxyUnreachable) {
            file { if (it.proxy == first) throw AppUpdateException(AppUpdateError.NoRelease) else throw IOException("reset") }
        }
    }

    @Test
    fun `a proxy without the release is asked about like GitHub, the next one still gets a chance`() = runTest {
        proxies = listOf(first, second)
        val missing = AppUpdateException(AppUpdateError.NoRelease)
        val found = access.api(API.toHttpUrl()) {
            when (it.url.host) {
                "second.example" -> "release"
                "first.example" -> throw missing
                else -> throw IOException("reset")
            }
        }
        assertEquals("release", found)
        assertError(AppUpdateError.NoRelease) {
            access.api(API.toHttpUrl()) { throw if (it.proxy == first) missing else IOException("reset") }
        }
        // 限流的那条线路可能只是暂时答不上来，不能说成没有版本
        val limited = AppUpdateException(AppUpdateError.RateLimited)
        assertError(AppUpdateError.RateLimited) {
            access.api(API.toHttpUrl()) { throw if (it.proxy == first) missing else if (it.proxy == second) limited else IOException("reset") }
        }
    }

    @Test
    fun `a proxy that answered the api is not made to wait behind a dead one`() = runTest {
        proxies = listOf(first, second)
        access.api(API.toHttpUrl()) { if (it.proxy == second) "release" else throw IOException("reset") }

        assertEquals("metadata", file { "metadata" })
        assertEquals(listOf("second.example"), hosts())
        assertTrue(tried.single().isWorthWaiting)

        // 再查接口时也不用先等不通的那个代理
        tried.clear()
        access.api(API.toHttpUrl()) { tried += it; if (it.isProxied) "release" else throw IOException("reset") }
        assertEquals(listOf("api.github.com", "second.example"), hosts())

        // 直连接口能通不代表直连能下文件，文件仍先走代理
        val fresh = GitHubAccess { proxies }
        fresh.api(API.toHttpUrl()) { "release" }
        assertEquals("first.example", fresh.file(FILE, ASSET) { it.url.host })
    }

    @Test
    fun `a proxy turned off meanwhile is not used any more`() = runTest {
        proxies = listOf(first, second)
        assertError(AppUpdateError.ProxyUnreachable) {
            file { proxies = emptyList(); throw IOException("reset") }
        }
        assertEquals(listOf("first.example", "github.com", "api.github.com"), hosts())
    }

    @Test
    fun `a wrong clock is found behind an earlier timeout`() = runTest {
        proxies = listOf(first)
        val expired = SSLHandshakeException("bad date").apply { initCause(CertificateNotYetValidException()) }
        val error = runCatching {
            access.api(API.toHttpUrl()) { throw if (it.isProxied) expired else IOException("timeout") }
        }.exceptionOrNull() as AppUpdateException
        assertEquals(AppUpdateError.Clock, error.error.refine(error, isConnected = true))
    }

    @Test
    fun `a broken file address is not a network problem`() = runTest {
        assertError(AppUpdateError.InvalidMetadata) { access.file("not a url", null) { "never" } }
    }

    private suspend fun <T> file(request: suspend (GitHubEndpoint) -> T): T =
        access.file(FILE, ASSET) { tried += it; request(it) }

    private fun hosts() = tried.map { it.url.host }

    private suspend fun assertError(expected: AppUpdateError, block: suspend () -> Any?) {
        try {
            block()
        } catch (error: AppUpdateException) {
            assertEquals(expected, error.error)
            return
        }
        fail("Expected $expected")
    }

    private companion object {
        const val FILE = "https://github.com/cwuom/NeriPlayer/releases/download/x/a.apk"
        const val API = "https://api.github.com/repos/cwuom/NeriPlayer/releases/latest"
        const val ASSET = "https://api.github.com/repos/cwuom/NeriPlayer/releases/assets/7"
    }
}
