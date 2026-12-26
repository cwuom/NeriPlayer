package moe.ouom.neriplayer.platform.netease.api.request

import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class NeteasePlaylistSubscriptionRequestTest {
    private val sessionCookies = mapOf(
        "MUSIC_U" to "account", "__csrf" to "csrf", "NMTID" to "device",
        "os" to "pc", "appver" to "8.10.35", "osver" to "10", "channel" to "netease", "clientSign" to "sign",
        "OS" to "android", "mobilename" to "phone", "deviceId" to "computer", "requestId" to "1"
    )

    @Test
    fun `the request is the web player's and keeps nothing of a client identity`() {
        for (subscribed in listOf(true, false)) {
            val request = request(subscribed)

            assertEquals(
                mapOf("MUSIC_U" to "account", "__csrf" to "csrf", "NMTID" to "device", "os" to "web"),
                cookies(request)
            )
            assertEquals(NETEASE_WEB_USER_AGENT, request.header("User-Agent"))
            assertEquals("https://music.163.com/", request.header("Referer"))
            assertEquals("csrf", request.url.queryParameter("csrf_token"))
            assertEquals("POST", request.method)
        }
    }

    @Test
    fun `only saving a playlist carries the verification token`() {
        val save = request(subscribed = true)
        val remove = request(subscribed = false)

        assertEquals("/weapi/playlist/subscribe", save.url.encodedPath)
        assertEquals("token", save.header("X-antiCheatToken"))
        assertEquals("/weapi/playlist/unsubscribe", remove.url.encodedPath)
        assertNull(remove.header("X-antiCheatToken"))
        assertNull("an empty token must not be sent", request(true, checkToken = " ").header("X-antiCheatToken"))
    }

    @Test
    fun `the sealed body names the playlist and repeats the token`() {
        val withoutToken = mapOf<String, Any>("id" to "91", "csrf_token" to "csrf")
        val cases = listOf(
            Triple(true, "token", withoutToken + ("checkToken" to "token")),
            Triple(true, "", withoutToken),
            Triple(false, "token", withoutToken)
        )
        for ((subscribed, checkToken, expected) in cases) {
            var sealed: Map<String, Any>? = null
            val request = buildNeteasePlaylistSubscriptionRequest(91L, subscribed, sessionCookies, checkToken) {
                sealed = it
                mapOf("params" to "sealed")
            }

            assertEquals(expected, sealed)
            assertEquals("params=sealed", Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        }
    }

    @Test
    fun `a playlist without a usable id is never sent`() {
        for (id in listOf(0L, -1L)) {
            assertThrows(IllegalArgumentException::class.java) {
                buildNeteasePlaylistSubscriptionRequest(id, true, sessionCookies, "token")
            }
        }
    }

    private fun request(subscribed: Boolean, checkToken: String = "token"): Request =
        buildNeteasePlaylistSubscriptionRequest(91L, subscribed, sessionCookies, checkToken)

    private fun cookies(request: Request): Map<String, String> =
        request.header("Cookie").orEmpty().split("; ").associate { it.substringBefore('=') to it.substringAfter('=') }
}
