package moe.ouom.neriplayer.platform.netease.api.auth

import android.content.Context
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseYdDeviceSnapshot
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseRiskControlException
import moe.ouom.neriplayer.platform.netease.api.client.neteaseApiFailureOrNull
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto
import org.json.JSONException
import org.json.JSONObject

private const val NETEASE_SMS_SEND_PATH = "/weapi/sms/captcha/sent"
private const val NETEASE_SMS_LOGIN_PATH = "/weapi/login/cellphone"
private const val NETEASE_PASSWORD_LOGIN_PATH = "/weapi/w/login/cellphone"
private const val NETEASE_PHONE_LOG_TAG = "NERI-NeteasePhoneLogin"
private const val NETEASE_DEFAULT_COUNTRY_CODE = "86"
private const val NETEASE_SUCCESS_CODE = 200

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

/**
 * 与 music.163.com 网页一致的手机号登录：短信验证码或密码（MD5）。
 * 每次登录都向易盾重新要一枚 checkToken，并带上 WebView 中的设备 Cookie，
 * 让请求和网页登录看起来是同一台设备，降低触发风控的概率
 */
class NeteasePhoneLoginClient internal constructor(
    private val transport: NeteaseWebLoginTransport,
    private val loginSnapshot: suspend () -> NeteaseYdDeviceSnapshot
) {
    constructor(context: Context) : this(
        transport = NeteaseWebLoginTransport(),
        loginSnapshot = NeteaseYdDeviceTokenProvider(context.applicationContext).let { provider ->
            { provider.getLoginSnapshot() }
        }
    )

    private val mutex = Mutex()

    @Throws(IOException::class)
    suspend fun sendSmsCode(phone: NeteasePhoneNumber): NeteasePhoneLoginResult = mutex.withLock {
        refreshDeviceIdentity()
        val json = post(
            NETEASE_SMS_SEND_PATH,
            mapOf("cellphone" to phone.number, "ctcode" to phone.countryCode)
        ).json
        val code = json.optInt("code", -1)
        NPLogger.d(NETEASE_PHONE_LOG_TAG, "send sms phone=${phone.masked} code=$code")
        if (code == NETEASE_SUCCESS_CODE) NeteasePhoneLoginResult.CodeSent else classifyNeteasePhoneLoginFailure(json)
    }

    @Throws(IOException::class)
    suspend fun loginWithSmsCode(phone: NeteasePhoneNumber, smsCode: String): NeteasePhoneLoginResult =
        login(
            path = NETEASE_SMS_LOGIN_PATH,
            phone = phone,
            params = buildNeteaseSmsLoginParams(phone, smsCode)
        )

    @Throws(IOException::class)
    suspend fun loginWithPassword(phone: NeteasePhoneNumber, password: String): NeteasePhoneLoginResult =
        login(
            path = NETEASE_PASSWORD_LOGIN_PATH,
            phone = phone,
            params = buildNeteasePasswordLoginParams(phone, password)
        )

    private suspend fun login(
        path: String,
        phone: NeteasePhoneNumber,
        params: Map<String, Any>
    ): NeteasePhoneLoginResult = mutex.withLock {
        val checkToken = refreshDeviceIdentity().token.ifBlank {
            // 网页拿不到易盾令牌时同样用随机串占位
            UUID.randomUUID().toString().replace("-", "")
        }
        val response = post(path, params + ("checkToken" to checkToken))
        val code = response.json.optInt("code", -1)
        NPLogger.d(NETEASE_PHONE_LOG_TAG, "login path=$path phone=${phone.masked} code=$code")
        if (code != NETEASE_SUCCESS_CODE) return@withLock classifyNeteasePhoneLoginFailure(response.json)
        val cookies = withContext(Dispatchers.IO) {
            transport.verifyConfirmedLogin(response.refreshToken, requireAccount = true)
        }
        transport.reset()
        if (cookies["MUSIC_U"].isNullOrBlank()) {
            NPLogger.w(NETEASE_PHONE_LOG_TAG, "login not confirmed by the account check, cookieKeys=${cookies.keys}")
            NeteasePhoneLoginResult.Rejected(code, null)
        } else {
            NeteasePhoneLoginResult.Success(cookies)
        }
    }

    /**
     * 每一步都从空会话开始：验证码只和手机号绑定，不依赖发码时的 Cookie；
     * 上一次失败的登录可能已经下发了账号 Cookie，不能带进下一次请求
     */
    private suspend fun refreshDeviceIdentity(): NeteaseYdDeviceSnapshot {
        transport.reset()
        val snapshot = try {
            loginSnapshot()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(NETEASE_PHONE_LOG_TAG, "device snapshot unavailable: ${error.javaClass.simpleName}")
            NeteaseYdDeviceSnapshot()
        }
        transport.seedCookieStoreFromSnapshot(neteaseDeviceCookiesOnly(snapshot.cookies))
        return snapshot
    }

    private suspend fun post(path: String, params: Map<String, Any>): PhoneLoginResponse =
        withContext(Dispatchers.IO) {
            val result = transport.executeWeApiPost(path, params, logBody = false)
            // 不挂 JSONException：它的消息里带着原始响应，可能含账号信息
            val json = try {
                JSONObject(result.text)
            } catch (_: JSONException) {
                throw IOException("NetEase phone login returned a non-JSON response (${result.text.length} chars)")
            }
            PhoneLoginResponse(json, result.refreshToken)
        }

    private class PhoneLoginResponse(val json: JSONObject, val refreshToken: String)
}

internal fun buildNeteaseSmsLoginParams(phone: NeteasePhoneNumber, smsCode: String): Map<String, Any> =
    linkedMapOf(
        "phone" to phone.number,
        "countrycode" to phone.countryCode,
        "captcha" to smsCode.trim(),
        "rememberLogin" to "true"
    )

/** 网页端只上传密码的 MD5；国家码为 86 时不带 countrycode */
internal fun buildNeteasePasswordLoginParams(phone: NeteasePhoneNumber, password: String): Map<String, Any> =
    linkedMapOf<String, Any>(
        "phone" to phone.number,
        "password" to NeteaseCrypto.md5Hex(password),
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
        neteaseApiFailureOrNull(json) is NeteaseRiskControlException -> NeteasePhoneLoginResult.RiskControlled(code)
        code in NETEASE_SECOND_VERIFY_CODES -> NeteasePhoneLoginResult.VerificationRequired(code, message)
        else -> NeteasePhoneLoginResult.Rejected(code, message)
    }
}
