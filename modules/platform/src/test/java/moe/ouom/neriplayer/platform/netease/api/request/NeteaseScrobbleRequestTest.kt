package moe.ouom.neriplayer.platform.netease.api.request

import moe.ouom.neriplayer.common.json.JsonUtil
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseScrobbleRequestTest {
    private val identity = NeteaseScrobbleIdentity(
        musicU = "MUSICU",
        sessionCookies = mapOf(
            "__csrf" to "csrf",
            "NMTID" to "nmtid",
            "_ntes_nuid" to "nuid",
            "os" to "pc",
            "appver" to "8.10.35"
        ),
        deviceName = "OnePlus 15"
    )

    @Test
    fun `device id is stable for one login on one phone and changes with the account or phone`() {
        val first = neteaseScrobbleDeviceId("token-a", "一加 15")

        assertEquals(first, neteaseScrobbleDeviceId("token-a", "一加 15"))
        assertNotEquals(first, neteaseScrobbleDeviceId("token-b", "一加 15"))
        assertNotEquals(first, neteaseScrobbleDeviceId("token-a", "Xiaomi 15"))
        assertTrue(first.matches(Regex("[0-9A-F]{32}")))
        assertEquals(first, NeteaseScrobbleIdentity("token-a", emptyMap(), " 一加 15\n").deviceId)
    }

    @Test
    fun `device name keeps what the phone shows and falls back when nothing printable is left`() {
        assertEquals("一加 15", neteaseScrobbleDeviceName("  一加\u0000 15\n"))
        assertEquals(NETEASE_SCROBBLE_FALLBACK_DEVICE_NAME, neteaseScrobbleDeviceName(" \t\r\n"))
        assertEquals("A".repeat(32), neteaseScrobbleDeviceName("A".repeat(40)))
        // 截断处正好落在表情的前半个代理时整个丢掉，不留半个字符
        val clipped = neteaseScrobbleDeviceName("A".repeat(31) + "\uD83C\uDFB5" + "tail")
        assertEquals("A".repeat(31), clipped)
    }

    @Test
    fun `records send play view then play duration with real seconds`() {
        val records = buildNeteaseScrobbleRecords(
            NeteaseScrobble(songId = 186016L, listenedSec = 213L, durationSec = 240L, completed = true),
            nowSec = 1_700_000_000L
        )

        assertEquals(2, records.size)
        val (plvTime, plvAction, plvJson) = records[0].split('\u0001')
        val (pldTime, pldAction, pldJson) = records[1].split('\u0001')
        assertEquals("1700000000", plvTime)
        assertEquals("1700000000", pldTime)
        assertEquals("_plv", plvAction)
        assertEquals("_pld", pldAction)
        val plv = JSONObject(plvJson)
        val pld = JSONObject(pldJson)
        assertEquals("186016", plv.getString("id"))
        assertEquals(240, plv.getInt("resource_time"))
        assertFalse(plv.has("time"))
        assertEquals(213, pld.getInt("time"))
        assertEquals(213, pld.getInt("realtime"))
        assertEquals("playend", pld.getString("end"))
        assertEquals("186016", pld.getString("sourceId"))
        // 不知道的值不能编造
        listOf("_addrefer", "_multirefers", "bitrate", "vipType", "fee").forEach { assertFalse(it, pld.has(it)) }
    }

    @Test
    fun `interrupted listens are marked and seconds are clamped to the song length`() {
        val pld = pldOf(NeteaseScrobble(1L, listenedSec = 500L, durationSec = 200L, completed = false))

        assertEquals("interrupt", pld.getString("end"))
        assertEquals(200, pld.getInt("time"))
    }

    @Test
    fun `unknown duration falls back to the listened seconds and zero listens report one second`() {
        assertEquals(95, pldOf(NeteaseScrobble(1L, 95L, 0L, true)).getInt("resource_time"))
        assertEquals(1, pldOf(NeteaseScrobble(1L, 0L, 0L, true)).getInt("time"))
        assertThrows(IllegalArgumentException::class.java) { NeteaseScrobble(0L, 30L, 0L, true) }
    }

    @Test
    fun `client log profile names the device and never leaks the web session os or appver`() {
        val profile = buildNeteaseClientLogProfile(identity, nowMs = 1_700_000_000_123L)

        assertEquals("pc", profile["os"])
        assertEquals("3.1.35.205293", profile["appver"])
        assertEquals("OnePlus 15", profile["mode"])
        assertEquals(identity.deviceId, profile["deviceId"])
        assertEquals("csrf", profile["__csrf"])
        assertEquals("nmtid", profile["NMTID"])
        assertEquals("${identity.deviceId.take(6).lowercase()}.1700000000123.01.0", profile["WNMCID"])

        val meta = JSONObject(String(neteaseClientLogMeta(profile)))
        assertEquals(profile.keys, meta.keys().asSequence().toSet())
        assertFalse(meta.has("__remember_me"))
        val cookie = neteaseClientLogCookieHeader(profile)
        assertTrue(cookie.contains("MUSIC_U=MUSICU"))
        assertTrue(cookie.contains("deviceId=${identity.deviceId}"))
        assertTrue(cookie.contains("mode=OnePlus%2015"))
        assertTrue(cookie.contains("__remember_me=true"))
        assertFalse(cookie.contains("8.10.35"))
    }

    @Test
    fun `client log cookie only encodes values that cannot be sent raw`() {
        val profile = buildNeteaseClientLogProfile(NeteaseScrobbleIdentity("MUSICU", emptyMap(), "一加 15"), nowMs = 1L)

        val cookie = neteaseClientLogCookieHeader(profile)
        assertTrue(cookie.contains("mode=%E4%B8%80%E5%8A%A0%2015"))
        assertTrue(cookie.contains("_ntes_nnid=,;"))
        assertTrue(cookie.all { it in ' '..'~' })
        // 加密元数据里保留原文
        assertEquals("一加 15", JSONObject(String(neteaseClientLogMeta(profile), Charsets.UTF_8)).getString("mode"))
    }

    @Test
    fun `upload counts as accepted only when the receipt names the file`() {
        val name = neteaseClientLogFileName(prefixSeed = -1, suffixSeed = -1L)

        assertTrue(name.matches(Regex("op_\\d{5}_0_\\d+")))
        assertTrue(neteaseClientLogAccepted("""{"code":200,"data":{"successfiles":["x","$name"]}}""", name))
        assertFalse(neteaseClientLogAccepted("""{"code":200,"data":{"successfiles":["x"]}}""", name))
        assertFalse(neteaseClientLogAccepted("""{"code":200,"data":"success"}""", name))
        assertFalse(neteaseClientLogAccepted("""{"code":301,"data":{"successfiles":["$name"]}}""", name))
        assertFalse(neteaseClientLogAccepted("<html>blocked</html>", name))
    }

    @Test
    fun `file name seeds stay inside the desktop client ranges`() {
        assertEquals("op_10000_0_1", neteaseClientLogFileName(0, 0L))
        assertEquals("op_99999_0_4294967295", neteaseClientLogFileName(89_999, 0xfffffffeL))
    }

    @Test
    fun `device name request uses the same device in header and cookie`() {
        val header = buildNeteaseDeviceNameHeader(identity, nowMs = 1_700_000_000_123L, requestSuffix = 7)
        val payload = JSONObject(JsonUtil.toJson(buildNeteaseDeviceNamePayload(identity, header)))

        assertEquals("OnePlus 15", payload.getString("deviceName"))
        assertEquals(identity.deviceId, payload.getJSONObject("header").getString("deviceId"))
        assertEquals("OnePlus 15", header["mobilename"])
        assertEquals("1700000000123_0007", header["requestId"])
        val cookie = neteaseEapiCookieHeader(header)
        assertTrue(cookie.contains("deviceId=${identity.deviceId}"))
        assertTrue(cookie.contains("os=pc"))
        assertTrue(cookie.contains("mobilename=OnePlus%2015"))
    }

    @Test
    fun `eapi cookie values are percent encoded like encodeURIComponent`() {
        assertEquals(
            "MUSIC_U=a%20b%2Bc; k=%E4%B8%AD",
            neteaseEapiCookieHeader(linkedMapOf("MUSIC_U" to "a b+c", "k" to "中"))
        )
    }

    @Test
    fun `device naming is retried only after the cooldown and stops once it succeeds`() {
        val naming = NeteaseScrobbleDeviceNaming(retryAfterMs = 1_000L)

        assertTrue(naming.shouldName("A", nowMs = 0L))
        naming.record("A", named = false, nowMs = 0L)
        assertFalse(naming.shouldName("A", nowMs = 999L))
        assertTrue(naming.shouldName("B", nowMs = 999L))
        assertTrue(naming.shouldName("A", nowMs = 1_000L))
        assertTrue(naming.shouldName("A", nowMs = -5L))
        naming.record("A", named = true, nowMs = 1_000L)
        assertFalse(naming.shouldName("A", nowMs = 10_000_000L))
    }

    private fun pldOf(scrobble: NeteaseScrobble): JSONObject =
        JSONObject(buildNeteaseScrobbleRecords(scrobble, nowSec = 1L)[1].split('\u0001')[2])
}
