package moe.ouom.neriplayer.platform.netease.api.request

import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseDesktopLikeRequestTest {
    private val identity = NeteaseScrobbleIdentity(
        musicU = "MUSICU",
        sessionCookies = mapOf("__csrf" to "csrf", "os" to "pc", "appver" to "8.10.35"),
        deviceName = "Alice's phone"
    )
    private val params = mapOf("alg" to "itembased", "trackId" to "42", "like" to true, "time" to "3")

    @Test
    fun `the cookie and the sealed body describe the same desktop client`() {
        val request = buildNeteaseDesktopLikeRequest(identity, params, nowMs = 1_700_000_000_123L)
        val cookies = cookies(request)
        val header = payload(request).getJSONObject("header")

        assertEquals("https://interface.music.163.com/eapi/radio/like", request.url.toString())
        assertEquals(cookies, header.keys().asSequence().associateWith(header::getString))
        assertEquals("pc", cookies["os"])
        assertEquals("MUSICU", cookies["MUSIC_U"])
        assertEquals("csrf", cookies["__csrf"])
        val version = checkNotNull(cookies["appver"])
        assertFalse("the web session version must not leak in", version == "8.10.35")
        assertTrue("NeteaseMusicDesktop/${version.substringBeforeLast('.')}" in request.header("User-Agent").orEmpty())
    }

    @Test
    fun `it is the device play reports use but does not tell its name`() {
        val request = buildNeteaseDesktopLikeRequest(identity, params, nowMs = 1L)

        assertEquals(neteaseScrobbleDeviceId("MUSICU", "Alice's phone"), cookies(request)["deviceId"])
        assertEquals("", cookies(request)["mobilename"])
        assertFalse("Alice" in payload(request).toString())
    }

    @Test
    fun `the song and the wanted state are sent as text`() {
        val payload = payload(buildNeteaseDesktopLikeRequest(identity, params + ("like" to false), nowMs = 1L))

        assertEquals("42", payload.get("trackId"))
        assertEquals("false", payload.get("like"))
        assertEquals("itembased", payload.get("alg"))
        assertEquals("3", payload.get("time"))
        assertEquals(false, payload.get("e_r"))
    }

    @Test
    fun `only answers that refuse the client itself are worth asking the web endpoint`() {
        for (refused in listOf("""{"code":524}""", """{"code":-460}""", """{"code":404}""")) {
            assertTrue(refused, isNeteaseDesktopLikeRefused(refused))
        }
        for (unknown in listOf("{}", "", "not json")) {
            assertFalse("the like may already be saved: $unknown", isNeteaseDesktopLikeRefused(unknown))
        }
        for (final in listOf(200, 301, 400, 401, 405, 502, 505, 512)) {
            assertFalse("$final", isNeteaseDesktopLikeRefused("""{"code":$final}"""))
        }
        assertEquals(listOf(400, 403, 404), listOf(200, 302, 400, 403, 404, 408, 429, 500, 503).filter(::isNeteaseDesktopLikeRefused))
    }

    private fun cookies(request: Request): Map<String, String> =
        request.header("Cookie").orEmpty().split("; ").associate { it.substringBefore('=') to it.substringAfter('=') }

    private fun payload(request: Request): JSONObject {
        val sealed = (request.body as FormBody).value(0).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val plain = Cipher.getInstance("AES/ECB/PKCS5Padding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec("e82ckenh8dichen8".toByteArray(), "AES"))
            String(doFinal(sealed), Charsets.UTF_8)
        }
        val (path, json) = plain.split("-36cd479b6b5-")
        assertEquals("/api/radio/like", path)
        return JSONObject(json)
    }
}
