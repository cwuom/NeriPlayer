package moe.ouom.neriplayer.core.update.route

import java.io.IOException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GitHubAccessTest {
    private val first = GitHubProxy("https://first.example/".toHttpUrl())
    private val filesOnly = GitHubProxy("https://files.example/".toHttpUrl(), servesApi = false)
    private var proxies = emptyList<GitHubProxy>()
    private val access = GitHubAccess { proxies }
    private val tried = mutableListOf<GitHubEndpoint>()

    @Test
    fun `without proxies only GitHub's own addresses are used`() = runTest {
        assertError(AppUpdateError.Network) { file { throw IOException("reset") } }

        assertEquals(listOf("github.com", "api.github.com"), hosts())
        assertEquals(listOf(false, true), tried.map { it.isLast })
        assertFalse(tried[0].throughApi)
        assertTrue(tried[1].throughApi)
        assertEquals("application/octet-stream", tried[1].request("test").build().header("Accept"))
    }

    @Test
    fun `files try the proxies first and the api asks GitHub first`() = runTest {
        proxies = listOf(first, filesOnly)

        assertError(AppUpdateError.ProxyUnreachable) { file { throw IOException("reset") } }
        assertEquals(listOf("first.example", "files.example", "github.com", "api.github.com"), hosts())

        tried.clear()
        assertError(AppUpdateError.ProxyUnreachable) {
            access.api(API.toHttpUrl()) { tried += it; throw AppUpdateException(AppUpdateError.RateLimited) }
        }
        assertEquals(listOf("api.github.com", "first.example"), hosts())
    }

    @Test
    fun `the address that worked is tried first for the next file`() = runTest {
        file { if (it.url.host == "github.com") throw IOException("blocked") else "metadata" }
        tried.clear()

        assertEquals("package", file { "package" })
        assertEquals(listOf("api.github.com"), hosts())
    }

    @Test
    fun `an answer from GitHub itself is final`() = runTest {
        listOf(AppUpdateError.NoRelease, AppUpdateError.Verification, AppUpdateError.InvalidMetadata, AppUpdateError.Storage)
            .forEach { expected ->
                tried.clear()
                assertError(expected) { file { throw AppUpdateException(expected) } }
                assertEquals(listOf("github.com"), hosts())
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
