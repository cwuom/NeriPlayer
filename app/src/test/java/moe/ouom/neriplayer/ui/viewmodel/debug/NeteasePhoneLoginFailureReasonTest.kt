package moe.ouom.neriplayer.ui.viewmodel.debug

import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.netease.api.auth.NeteasePhoneLoginResult
import moe.ouom.neriplayer.ui.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Test

class NeteasePhoneLoginFailureReasonTest {

    @Test
    fun `risk control asks for another network and keeps the code`() {
        assertEquals(
            UiText.Resource(AppR.string.auth_netease_risk_control, listOf(-462)),
            neteasePhoneLoginFailureReason(NeteasePhoneLoginResult.RiskControlled(-462))
        )
    }

    @Test
    fun `extra account verification points to qr login`() {
        assertEquals(
            UiText.Resource(AppR.string.auth_netease_verify_unavailable),
            neteasePhoneLoginFailureReason(NeteasePhoneLoginResult.VerificationRequired(8821, "需要行为验证码验证"))
        )
    }

    @Test
    fun `plain rejection shows the server message`() {
        assertEquals(
            UiText.Literal("密码错误"),
            neteasePhoneLoginFailureReason(NeteasePhoneLoginResult.Rejected(502, "密码错误"))
        )
        assertEquals(
            UiText.Resource(AppR.string.auth_login_retry),
            neteasePhoneLoginFailureReason(NeteasePhoneLoginResult.Rejected(400, null))
        )
    }
}
