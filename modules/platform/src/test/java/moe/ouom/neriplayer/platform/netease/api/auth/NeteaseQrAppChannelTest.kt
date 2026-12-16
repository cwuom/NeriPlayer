package moe.ouom.neriplayer.platform.netease.api.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseQrAppChannelTest {

    @Test
    fun `a new device gets its own id in the format the client api expects`() {
        val first = NeteaseQrAppDevice().deviceId
        val second = NeteaseQrAppDevice().deviceId

        assertTrue(first, Regex("[0-9A-F]{52}").matches(first))
        assertNotEquals("每次登录都该是一台新设备", first, second)
    }

    @Test
    fun `fetching and checking a code describe the same device`() {
        val device = NeteaseQrAppDevice(deviceId = "ABCDEF")

        val unikeyHeader = device.unikeyParams(nowMs = 1_700_000_000_123L)["header"] as Map<*, *>
        val checkParams = device.checkParams(key = "unikey-1", nowMs = 1_700_000_005_456L)
        val checkHeader = checkParams["header"] as Map<*, *>

        assertEquals(3, checkParams["type"])
        assertEquals("unikey-1", checkParams["key"])
        assertEquals("ABCDEF", unikeyHeader["deviceId"])
        assertEquals("ABCDEF", checkHeader["deviceId"])
        assertEquals("pc", checkHeader["os"])
        assertEquals("1700000005", checkHeader["buildver"])
        assertEquals("1700000005456_0456", checkHeader["requestId"])
        assertEquals("请求头和 Cookie 里的设备信息必须一致", "ABCDEF", device.cookies()["deviceId"])
    }

    @Test
    fun `device cookies never leak into the saved account cookies`() {
        val device = NeteaseQrAppDevice(deviceId = "ABCDEF")
        val fromServer = mapOf("MUSIC_U" to "token", "__csrf" to "csrf", "NMTID" to "nmtid")

        val saved = device.withoutDeviceCookies(fromServer + device.cookies())

        assertEquals(fromServer, saved)
    }

    @Test
    fun `the app login url carries only the code key`() {
        assertEquals("https://music.163.com/login?codekey=unikey-1", buildNeteaseQrAppLoginUrl("unikey-1"))
    }
}
