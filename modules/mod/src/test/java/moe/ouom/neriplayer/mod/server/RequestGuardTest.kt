package moe.ouom.neriplayer.mod.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestGuardTest {
    private var key = "secret"
    private val guard = RequestGuard(8790, open = false, origins = setOf("https://example.com")) { key }
    private val open = RequestGuard(8790, open = true, origins = emptySet()) { error("an open server has no key") }

    private fun headers(vararg more: Pair<String, String>) = mapOf("host" to "192.168.1.5:8790", *more)
    private fun refusal(guard: RequestGuard = this.guard, query: String = "", vararg more: Pair<String, String>) =
        assertThrows(RequestRefused::class.java) { guard.admit(headers(*more), query) }.status

    @Test
    fun theKeyMayComeInThreeWays() {
        val first = guard.admit(headers(), "page=2&key=secret&q=a%20b")
        assertEquals("the script does not see the key", "page=2&q=a%20b", first.query)
        val cookie = checkNotNull(first.cookie)
        assertTrue(cookie, "HttpOnly" in cookie && "SameSite=Strict" in cookie)
        assertNull(guard.admit(headers("authorization" to "bearer secret"), "").cookie)
        guard.admit(headers("cookie" to "a=b; ${cookie.substringBefore(';')}"), "")
    }

    @Test
    fun aMissingOrOldKeyIsRefused() {
        assertEquals(401, refusal())
        assertEquals(401, refusal(query = "key=wrong"))
        assertEquals(401, refusal(query = "key="))
        assertEquals("a wrong key is not saved by a good cookie", 401, refusal(query = "key=wrong", more = arrayOf("cookie" to "neri_key_8790=secret")))
        assertEquals("the cookie of another port does not count", 401, refusal(more = arrayOf("cookie" to "neri_key_8791=secret")))
        key = "renewed"
        assertEquals(401, refusal(query = "key=secret"))
    }

    @Test
    fun aRequestThatGotInWithTheOldKeyIsRefusedLater() {
        val admitted = listOf(
            guard.admit(headers(), "key=secret"),
            guard.admit(headers("authorization" to "Bearer secret"), ""),
            guard.admit(headers("cookie" to "neri_key_8790=secret"), "")
        )
        admitted.forEach { it.recheck() }
        key = "renewed"
        for (admission in admitted) assertEquals(401, assertThrows(RequestRefused::class.java) { admission.recheck() }.status)
        guard.admit(headers(), "key=renewed").recheck()
        open.admit(headers(), "").recheck()
    }

    @Test
    fun aWebsiteCannotPointItsNameAtThisDevice() {
        for (host in listOf("evil.example", "evil.example:8790", "", "127.0.0.1.evil.example")) {
            assertEquals(host, 403, assertThrows(RequestRefused::class.java) { open.admit(mapOf("host" to host), "") }.status)
        }
        assertEquals(403, assertThrows(RequestRefused::class.java) { open.admit(emptyMap(), "") }.status)
        for (host in listOf("localhost:8790", "127.0.0.1:8790", "[::1]:8790", "10.0.0.2")) open.admit(mapOf("host" to host), "")
    }

    @Test
    fun otherWebsitesAreRefusedUnlessTheModNamesThem() {
        assertEquals(403, refusal(open, more = arrayOf("origin" to "https://example.com")))
        assertEquals(403, refusal(open, more = arrayOf("origin" to "null")))
        assertEquals(403, refusal(open, more = arrayOf("sec-fetch-site" to "cross-site", "sec-fetch-mode" to "no-cors")))
        open.admit(headers("sec-fetch-site" to "cross-site", "sec-fetch-mode" to "navigate"), "")
        assertNull(open.admit(headers("origin" to "http://192.168.1.5:8790", "sec-fetch-site" to "same-origin"), "").allowedOrigin)
        assertEquals(401, refusal(more = arrayOf("origin" to "https://example.com")))
        assertEquals("https://example.com", guard.admit(headers("origin" to "https://example.com", "authorization" to "Bearer secret"), "").allowedOrigin)
        assertEquals(
            "a cookie is not enough for another website", 401,
            refusal(more = arrayOf("origin" to "https://example.com", "sec-fetch-site" to "cross-site", "cookie" to "neri_key_8790=secret"))
        )
    }

    @Test
    fun aPreflightNeedsAnAllowedOriginOnly() {
        assertEquals("https://example.com", guard.preflight(headers("origin" to "https://example.com")))
        assertEquals(403, assertThrows(RequestRefused::class.java) { guard.preflight(headers("origin" to "https://evil.example")) }.status)
        assertEquals(403, assertThrows(RequestRefused::class.java) { guard.preflight(mapOf("host" to "evil.example", "origin" to "https://example.com")) }.status)
    }
}
