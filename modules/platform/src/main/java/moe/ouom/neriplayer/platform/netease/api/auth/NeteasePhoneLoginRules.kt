package moe.ouom.neriplayer.platform.netease.api.auth

import moe.ouom.neriplayer.platform.netease.api.client.isNeteaseRiskControlCode
import org.json.JSONObject

internal const val NETEASE_PASSWORD_LOGIN_PATH = "/weapi/w/login/cellphone"
internal const val NETEASE_SMS_LOGIN_PATH = "/weapi/login/cellphone"
internal const val NETEASE_SMS_SEND_PATH = "/weapi/sms/captcha/sent"
private const val NETEASE_DEFAULT_COUNTRY_CODE = "86"

// 官方客户端 ee0.i.E(): 需要跳转二次验证页的业务码；8821 是网页端的行为验证码
private val NETEASE_SECOND_VERIFY_CODES = setOf(702, 8810, 8820, 8821, 8830, 8860, 10001, 10002, 10003, 10004)

// 账号凭据只能来自本次登录响应；WebView 里可能残留旧版本在主进程登录过的账号
private val NETEASE_CREDENTIAL_COOKIES = setOf("__csrf", "__remember_me")
private const val NETEASE_CREDENTIAL_COOKIE_PREFIX = "MUSIC_"

/** 手机号与国家码；构造时已规整为纯数字 */
data class NeteasePhoneNumber(val countryCode: String, val number: String) {
    /** 11 位以上保留首 3 尾 4 位，较短的号码只保留尾 2 位，保证至少遮住一半 */
    val masked: String
        get() = when {
            number.length >= 11 -> number.take(3) + "****" + number.takeLast(4)
            number.length >= 4 -> "****" + number.takeLast(2)
            else -> "****"
        }

    companion object {
        private val MAINLAND_MOBILE = Regex("^1\\d{10}$")
        private val GENERIC_NUMBER = Regex("^\\d{4,15}$")
        private val COUNTRY_CODE = Regex("^\\d{1,4}$")

        fun parseOrNull(countryCode: String, number: String): NeteasePhoneNumber? {
            val code = countryCode.trim().removePrefix("+").ifBlank { NETEASE_DEFAULT_COUNTRY_CODE }
            val digits = number.filter(Char::isDigit)
            if (!COUNTRY_CODE.matches(code) || digits.length != number.count { !it.isWhitespace() && it != '-' }) {
                return null
            }
            val valid = if (code == NETEASE_DEFAULT_COUNTRY_CODE) MAINLAND_MOBILE.matches(digits) else GENERIC_NUMBER.matches(digits)
            return if (valid) NeteasePhoneNumber(code, digits) else null
        }
    }
}

sealed interface NeteasePhoneLoginResult {
    data object CodeSent : NeteasePhoneLoginResult

    data class Success(val cookies: Map<String, String>) : NeteasePhoneLoginResult

    /** 出口网络被风控（-462 等）。网易的验证页只能在官方客户端内完成，只能换网络或改用扫码 */
    data class RiskControlled(val code: Int) : NeteasePhoneLoginResult

    /** 账号需要行为验证码或二次验证，这里无法完成，只能改用扫码登录 */
    data class VerificationRequired(val code: Int, val message: String?) : NeteasePhoneLoginResult

    /** 验证码错误、密码错误、发送次数超限等，原样带回服务端提示 */
    data class Rejected(val code: Int, val message: String?) : NeteasePhoneLoginResult
}

internal fun buildNeteaseSmsLoginParams(phone: NeteasePhoneNumber, smsCode: String): Map<String, Any> =
    linkedMapOf(
        "phone" to phone.number,
        "countrycode" to phone.countryCode,
        "captcha" to smsCode.trim(),
        "rememberLogin" to "true"
    )

/** 网页端只上传密码的 MD5；国家码为 86 时不带 countrycode */
internal fun buildNeteaseHashedPasswordLoginParams(phone: NeteasePhoneNumber, passwordMd5: String): Map<String, Any> =
    linkedMapOf<String, Any>(
        "phone" to phone.number,
        "password" to passwordMd5,
        "rememberLogin" to "true"
    ).apply {
        if (phone.countryCode != NETEASE_DEFAULT_COUNTRY_CODE) put("countrycode", phone.countryCode)
    }

internal fun neteaseDeviceCookiesOnly(cookies: Map<String, String>): Map<String, String> =
    cookies.filterKeys { name ->
        !name.startsWith(NETEASE_CREDENTIAL_COOKIE_PREFIX) && name !in NETEASE_CREDENTIAL_COOKIES
    }

internal fun classifyNeteasePhoneLoginFailure(json: JSONObject): NeteasePhoneLoginResult {
    val code = json.optInt("code", -1)
    val message = json.optString("message").ifBlank { json.optString("msg") }.takeIf(String::isNotBlank)
    return when {
        isNeteaseRiskControlCode(code) -> NeteasePhoneLoginResult.RiskControlled(code)
        code in NETEASE_SECOND_VERIFY_CODES -> NeteasePhoneLoginResult.VerificationRequired(code, message)
        else -> NeteasePhoneLoginResult.Rejected(code, message)
    }
}
