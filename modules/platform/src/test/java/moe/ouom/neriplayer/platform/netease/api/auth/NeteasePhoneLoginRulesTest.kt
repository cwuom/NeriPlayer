package moe.ouom.neriplayer.platform.netease.api.auth

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class NeteasePhoneLoginRulesTest {
    @Test
    fun `phone numbers are validated per country code`() {
        assertEquals(NeteasePhoneNumber("86", "13800138000"), NeteasePhoneNumber.parseOrNull("", "138 0013-8000"))
        assertEquals(NeteasePhoneNumber("852", "61234567"), NeteasePhoneNumber.parseOrNull("+852", "61234567"))
        assertNull(NeteasePhoneNumber.parseOrNull("86", "1380013800"))
        assertNull(NeteasePhoneNumber.parseOrNull("86", "23800138000"))
        assertNull(NeteasePhoneNumber.parseOrNull("86", "1380013800a"))
        assertNull(NeteasePhoneNumber.parseOrNull("12345", "61234567"))
        assertEquals("138****8000", NeteasePhoneNumber("86", "13800138000").masked)
        assertEquals("****67", NeteasePhoneNumber("852", "1234567").masked)
        assertEquals("****", NeteasePhoneNumber("1", "123").masked)
    }

    @Test
    fun `login params follow the web forms`() {
        val mainland = NeteasePhoneNumber("86", "13800138000")
        val overseas = NeteasePhoneNumber("852", "61234567")

        assertEquals(
            mapOf("phone" to "13800138000", "countrycode" to "86", "captcha" to "1234", "rememberLogin" to "true"),
            buildNeteaseSmsLoginParams(mainland, " 1234 ")
        )
        val password = buildNeteaseHashedPasswordLoginParams(mainland, "5ebe2294ecd0e0f08eab7690d2a6ee69")
        assertEquals("5ebe2294ecd0e0f08eab7690d2a6ee69", password["password"])
        assertFalse(password.containsKey("countrycode"))
        assertEquals("852", buildNeteaseHashedPasswordLoginParams(overseas, "5ebe2294ecd0e0f08eab7690d2a6ee69")["countrycode"])
    }

    @Test
    fun `failures are split into risk control, verification and plain rejection`() {
        val waf = classifyNeteasePhoneLoginFailure(
            JSONObject("""{"code":-462,"data":{"url":"https://st.music.163.com/encrypt-pages?id=1","blockText":"请验证"}}""")
        )
        val secondVerify = classifyNeteasePhoneLoginFailure(
            JSONObject("""{"code":8821,"message":"需要行为验证码验证","redirectUrl":"https://evil.example/"}""")
        )
        val wrongCode = classifyNeteasePhoneLoginFailure(JSONObject("""{"code":503,"message":"验证码错误"}"""))

        assertEquals(NeteasePhoneLoginResult.RiskControlled(-462), waf)
        assertEquals(NeteasePhoneLoginResult.VerificationRequired(8821, "需要行为验证码验证"), secondVerify)
        assertEquals(NeteasePhoneLoginResult.Rejected(503, "验证码错误"), wrongCode)
    }
}
