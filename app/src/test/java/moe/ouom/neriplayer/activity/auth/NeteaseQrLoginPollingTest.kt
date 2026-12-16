package moe.ouom.neriplayer.activity.auth

import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginChannel
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginCheckResult
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseQrLoginPollingTest {

    private val session = NeteaseQrLoginSession(
        key = "unikey-1",
        chainId = "v1_device_web_login_1",
        ydDeviceToken = "yd-token",
        seedCookieKeys = setOf("NMTID"),
        qrContent = "https://music.163.com/st/platform/scanlogin?codekey=unikey-1"
    )

    @Test
    fun `server status codes map to what the page should do`() {
        assertEquals(NeteaseQrPollOutcome.Waiting, classify(801))
        assertEquals(NeteaseQrPollOutcome.Scanned, classify(802))
        assertEquals(NeteaseQrPollOutcome.Expired, classify(800))
        assertEquals(
            NeteaseQrPollOutcome.Confirmed(mapOf("MUSIC_U" to "token")),
            classify(803, cookies = mapOf("MUSIC_U" to "token"))
        )
    }

    @Test
    fun `a confirmed login without the credential cookie is not treated as success`() {
        assertEquals(NeteaseQrPollOutcome.ConfirmedWithoutCredential, classify(803))
        assertEquals(
            NeteaseQrPollOutcome.ConfirmedWithoutCredential,
            classify(803, cookies = mapOf("__csrf" to "csrf", "MUSIC_U" to " "))
        )
    }

    @Test
    fun `risk control codes reject the code instead of retrying it`() {
        assertEquals(NeteaseQrPollOutcome.Rejected("请完成验证操作"), classify(-462, message = "请完成验证操作"))
        assertEquals(NeteaseQrPollOutcome.Rejected("code=8821"), classify(8821))
    }

    @Test
    fun `unknown codes are retryable glitches that keep the server message`() {
        assertEquals(NeteaseQrPollOutcome.Glitch("服务繁忙"), classify(500, message = "服务繁忙"))
        assertEquals(NeteaseQrPollOutcome.Glitch("code=502"), classify(502))
    }

    @Test
    fun `a rejected channel hands over to the other one only once`() {
        val tolerance = NeteaseQrPollTolerance()

        assertEquals(NeteaseQrLoginChannel.APP, tolerance.channelAfterRejection(NeteaseQrLoginChannel.WEB))
        assertNull("两套接口都被拒后不能来回切", tolerance.channelAfterRejection(NeteaseQrLoginChannel.APP))

        tolerance.reset()
        assertEquals(NeteaseQrLoginChannel.WEB, tolerance.channelAfterRejection(NeteaseQrLoginChannel.APP))
    }

    @Test
    fun `rejected channels stay excluded until the user starts over`() {
        val tolerance = NeteaseQrPollTolerance()
        assertTrue(tolerance.rejectedChannels().isEmpty())

        tolerance.channelAfterRejection(NeteaseQrLoginChannel.WEB)
        // 过期自动换码不算重新开始，被拒的接口仍然不能用
        tolerance.tryAutoRefresh()
        assertEquals(setOf(NeteaseQrLoginChannel.WEB), tolerance.rejectedChannels())

        tolerance.reset()
        assertTrue(tolerance.rejectedChannels().isEmpty())
    }

    @Test
    fun `retries back off and stop after too many consecutive failures`() {
        val tolerance = NeteaseQrPollTolerance(maxConsecutiveGlitches = 7)

        val delays = List(7) { tolerance.nextRetryDelayMs() }

        assertEquals(listOf<Long?>(1_000, 2_000, 3_000, 4_000, 5_000, 5_000, 5_000), delays)
        assertNull("连续失败超过上限后不该再重试", tolerance.nextRetryDelayMs())
    }

    @Test
    fun `a healthy poll forgives earlier failures`() {
        val tolerance = NeteaseQrPollTolerance(maxConsecutiveGlitches = 2)
        tolerance.nextRetryDelayMs()
        tolerance.nextRetryDelayMs()

        tolerance.onHealthyPoll()

        assertEquals(1_000L, tolerance.nextRetryDelayMs())
    }

    @Test
    fun `expired codes are replaced automatically only a limited number of times`() {
        val tolerance = NeteaseQrPollTolerance(maxAutoRefreshes = 2)

        assertTrue(tolerance.tryAutoRefresh())
        assertTrue(tolerance.tryAutoRefresh())
        assertFalse("没人扫码时不能无限换码", tolerance.tryAutoRefresh())

        tolerance.reset()
        assertTrue("用户手动刷新后额度重新算", tolerance.tryAutoRefresh())
    }

    @Test
    fun `a saved session survives the round trip without the credential cookie`() {
        val saved = NeteaseQrSavedSession(
            session = session,
            cookies = mapOf("NMTID" to "nmtid", "MUSIC_U" to "secret"),
            createdAtMs = 1_000L
        )

        val restored = decodeNeteaseQrSavedSession(encodeNeteaseQrSavedSession(saved), nowMs = 61_000L)

        assertEquals(session, restored?.session)
        assertEquals(mapOf("NMTID" to "nmtid"), restored?.cookies)
        assertEquals(1_000L, restored?.createdAtMs)
    }

    @Test
    fun `a saved session remembers which channel issued the code`() {
        val appSession = session.copy(channel = NeteaseQrLoginChannel.APP)
        val encoded = encodeNeteaseQrSavedSession(NeteaseQrSavedSession(appSession, emptyMap(), createdAtMs = 1_000L))

        assertEquals(NeteaseQrLoginChannel.APP, decodeNeteaseQrSavedSession(encoded, nowMs = 2_000L)?.session?.channel)
    }

    @Test
    fun `stale or broken saved sessions are dropped`() {
        val encoded = encodeNeteaseQrSavedSession(NeteaseQrSavedSession(session, emptyMap(), createdAtMs = 1_000L))

        assertNull(decodeNeteaseQrSavedSession(encoded, nowMs = 1_000L + NETEASE_QR_SAVED_SESSION_MAX_AGE_MS + 1))
        assertNull("生成时间在未来说明时钟被改过", decodeNeteaseQrSavedSession(encoded, nowMs = 0L))
        assertNull(decodeNeteaseQrSavedSession(null, nowMs = 2_000L))
        assertNull(decodeNeteaseQrSavedSession("not json", nowMs = 2_000L))
        assertNull(decodeNeteaseQrSavedSession("""{"key":"","qrContent":"x","createdAtMs":1000}""", nowMs = 2_000L))
    }

    private fun classify(
        code: Int,
        message: String = "",
        cookies: Map<String, String> = emptyMap()
    ) = classifyNeteaseQrCheck(NeteaseQrLoginCheckResult(code = code, message = message, cookies = cookies))
}
