package moe.ouom.neriplayer.mod.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestGuardTest {
    private var key = "secret"
    private val guard = RequestGuard(open = false, origins = setOf("https://example.com")) { key }
    private val open = RequestGuard(open = true, origins = emptySet()) { error("an open server has no key") }

    private fun headers(vararg more: Pair<String, String>) = mapOf("host" to "192.168.1.5:8790", *more)
    private fun refusal(guard: RequestGuard = this.guard, path: String = "/", query: String = "", vararg more: Pair<String, String>) =
        assertThrows(RequestRefused::class.java) { guard.admit(headers(*more), path, query) }.status

    @Test
    fun theKeyMayComeInThreeWays() {
        for (admission in listOf(
            guard.admit(headers(), "/song/晴天", "page=2&key=secret&q=a%20b"),
            guard.admit(headers(), "/~secret/song/晴天", "page=2&q=a%20b"),
            guard.admit(headers("authorization" to "bearer secret"), "/song/晴天", "page=2&q=a%20b")
        )) {
            assertEquals("the script does not see the key", listOf("/song/晴天", "page=2&q=a%20b"), listOf(admission.path, admission.query))
            assertNull(admission.redirect)
        }
        assertEquals("/", guard.admit(headers(), "/~secret", "").path)
    }

    /** Cookie 不分端口，放在网址里的只有这个端口的网页拿得到 */
    @Test
    fun aBrowserMovesToAnAddressOfThisPortOnly() {
        val page = arrayOf("accept" to "text/html,application/xhtml+xml")
        assertEquals("/~secret/", guard.admit(headers(*page), "/", "key=secret").redirect)
        assertEquals("/~secret/a%20b/%E6%99%B4?q=1", guard.admit(headers(*page), "/a b/晴", "key=secret&q=1").redirect)
        assertNull("it is there already", guard.admit(headers(*page), "/~secret/", "").redirect)

        val inside = "referer" to "http://192.168.1.5:8790/~secret/list?q=1"
        assertEquals("/~secret//evil.example/x?a=1", guard.admit(headers(inside), "//evil.example/x", "a=1").redirect)
        val sent = guard.admit(headers(inside), "/api/next", "", reads = false)
        assertEquals("a body is not sent twice", listOf("/api/next", null), listOf(sent.path, sent.redirect))
        for (elsewhere in listOf("http://192.168.1.5:8888/~secret/", "http://192.168.1.5:8790/~wrong/", "http://192.168.1.5:8790/secret")) {
            assertEquals(elsewhere, 401, refusal(more = arrayOf("referer" to elsewhere)))
        }
    }

    @Test
    fun aMissingOrOldKeyIsRefused() {
        assertEquals(401, refusal())
        assertEquals(401, refusal(query = "key=wrong"))
        assertEquals(401, refusal(query = "key="))
        assertEquals(401, refusal(path = "/~wrong/"))
        assertEquals("a wrong key is not saved by a good page", 401, refusal(query = "key=wrong", more = arrayOf("referer" to "http://192.168.1.5:8790/~secret/")))
        assertEquals("a cookie reaches every port of this device", 401, refusal(more = arrayOf("cookie" to "neri_key_8790=secret")))
        key = "renewed"
        assertEquals(401, refusal(query = "key=secret"))
    }

    @Test
    fun aRequestThatGotInWithTheOldKeyIsRefusedLater() {
        val admitted = listOf(
            guard.admit(headers(), "/", "key=secret"),
            guard.admit(headers("authorization" to "Bearer secret"), "/", ""),
            guard.admit(headers(), "/~secret/", ""),
            guard.admit(headers("referer" to "http://192.168.1.5:8790/~secret/"), "/", "")
        )
        admitted.forEach { it.recheck() }
        key = "renewed"
        for (admission in admitted) assertEquals(401, assertThrows(RequestRefused::class.java) { admission.recheck() }.status)
        guard.admit(headers(), "/", "key=renewed").recheck()
        open.admit(headers(), "/", "").recheck()
    }

    @Test
    fun aWebsiteCannotPointItsNameAtThisDevice() {
        for (host in listOf("evil.example", "evil.example:8790", "", "127.0.0.1.evil.example")) {
            assertEquals(host, 403, assertThrows(RequestRefused::class.java) { open.admit(mapOf("host" to host), "/", "") }.status)
        }
        assertEquals(403, assertThrows(RequestRefused::class.java) { open.admit(emptyMap(), "/", "") }.status)
        for (host in listOf("localhost:8790", "127.0.0.1:8790", "[::1]:8790", "10.0.0.2")) open.admit(mapOf("host" to host), "/", "")
    }

    @Test
    fun otherWebsitesAreRefusedUnlessTheModNamesThem() {
        assertEquals(403, refusal(open, more = arrayOf("origin" to "https://example.com")))
        assertEquals(403, refusal(open, more = arrayOf("origin" to "null")))
        assertEquals(403, refusal(open, more = arrayOf("sec-fetch-site" to "cross-site", "sec-fetch-mode" to "no-cors")))
        open.admit(headers("sec-fetch-site" to "cross-site", "sec-fetch-mode" to "navigate"), "/", "")
        assertNull(open.admit(headers("origin" to "http://192.168.1.5:8790", "sec-fetch-site" to "same-origin"), "/", "").allowedOrigin)
        assertEquals(401, refusal(more = arrayOf("origin" to "https://example.com")))
        assertEquals("https://example.com", guard.admit(headers("origin" to "https://example.com", "authorization" to "Bearer secret"), "/", "").allowedOrigin)
    }

    @Test
    fun aPreflightNeedsAnAllowedOriginOnly() {
        assertEquals("https://example.com", guard.preflight(headers("origin" to "https://example.com")))
        assertEquals(403, assertThrows(RequestRefused::class.java) { guard.preflight(headers("origin" to "https://evil.example")) }.status)
        assertEquals(403, assertThrows(RequestRefused::class.java) { guard.preflight(mapOf("host" to "evil.example", "origin" to "https://example.com")) }.status)
    }
}
