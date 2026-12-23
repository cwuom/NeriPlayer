package moe.ouom.neriplayer.engine.account

import moe.ouom.neriplayer.platform.netease.api.auth.NETEASE_PASSWORD_LOGIN_PATH
import moe.ouom.neriplayer.platform.netease.api.auth.NETEASE_SMS_LOGIN_PATH
import moe.ouom.neriplayer.platform.netease.api.auth.NETEASE_SMS_SEND_PATH
import moe.ouom.neriplayer.platform.netease.api.auth.NeteasePhoneLoginResult
import moe.ouom.neriplayer.platform.netease.api.auth.NeteasePhoneNumber
import moe.ouom.neriplayer.platform.netease.api.auth.buildNeteaseHashedPasswordLoginParams
import moe.ouom.neriplayer.platform.netease.api.auth.buildNeteaseSmsLoginParams
import moe.ouom.neriplayer.platform.netease.api.auth.classifyNeteasePhoneLoginFailure
import org.json.JSONObject

/** 手机号登录要发的三种表单和对回复的判断，和安卓同一份 */
class NeteasePhoneForm private constructor(private val phone: NeteasePhoneNumber) {
    val sendCode: Pair<String, String> get() = NETEASE_SMS_SEND_PATH to JSONObject(mapOf<String, Any>("cellphone" to phone.number, "ctcode" to phone.countryCode)).toString()

    fun withCode(code: String, checkToken: String): Pair<String, String> =
        NETEASE_SMS_LOGIN_PATH to JSONObject(buildNeteaseSmsLoginParams(phone, code) + ("checkToken" to checkToken)).toString()

    fun withPassword(passwordMd5: String, checkToken: String): Pair<String, String> =
        NETEASE_PASSWORD_LOGIN_PATH to JSONObject(buildNeteaseHashedPasswordLoginParams(phone, passwordMd5) + ("checkToken" to checkToken)).toString()

    companion object {
        /** 号码不对时返回 null；区号空着按 86 */
        fun of(countryCode: String, number: String): NeteasePhoneForm? = NeteasePhoneNumber.parseOrNull(countryCode, number)?.let(::NeteasePhoneForm)

        /** 只在业务码不是 200 时用 */
        fun failure(answer: String): NeteasePhoneLoginResult = classifyNeteasePhoneLoginFailure(JSONObject(answer))
    }
}
