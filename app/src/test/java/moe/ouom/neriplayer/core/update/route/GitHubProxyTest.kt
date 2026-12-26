package moe.ouom.neriplayer.core.update.route

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubProxyTest {
    @Test
    fun `proxies stay out of the way until the user turns them on`() {
        assertTrue(GitHubProxyPreference().proxies.isEmpty())
        assertTrue(GitHubProxyPreference(enabled = false, address = "https://mirror.example/").proxies.isEmpty())
        assertEquals(GitHubProxy.builtIn, GitHubProxyPreference(enabled = true).proxies)
    }

    @Test
    fun `a custom address replaces the built in proxies`() {
        assertEquals(
            listOf("mirror.example"),
            GitHubProxyPreference(enabled = true, address = "mirror.example").proxies.map { it.host }
        )
    }

    @Test
    fun `addresses are normalised to an https prefix`() {
        mapOf(
            " mirror.example " to "https://mirror.example/",
            "https://mirror.example" to "https://mirror.example/",
            "https://mirror.example/gh" to "https://mirror.example/gh/",
            "https://mirror.example/gh/" to "https://mirror.example/gh/",
            "https://mirror.example/https://github.com/cwuom/NeriPlayer" to "https://mirror.example/"
        ).forEach { (typed, expected) -> assertEquals(typed, expected, GitHubProxy.parse(typed)?.prefix.toString()) }
    }

    @Test
    fun `unusable addresses are rejected`() {
        listOf(
            "", "   ", "mirror", "http://mirror.example", "ftp://mirror.example", "https://user:pass@mirror.example",
            "https://mirror.example/?url=", "https://mirror.example/#a", "https://github.com", "https://api.github.com/", "https://"
        ).forEach { assertNull(it, GitHubProxy.parse(it)) }
    }

    @Test
    fun `the whole GitHub address follows the prefix, query included`() {
        val proxy = checkNotNull(GitHubProxy.parse("mirror.example/gh"))

        assertEquals(
            "https://mirror.example/gh/https://api.github.com/repos/a/b/releases?per_page=20",
            proxy.wrap("https://api.github.com/repos/a/b/releases?per_page=20".toHttpUrl()).toString()
        )
    }
}
