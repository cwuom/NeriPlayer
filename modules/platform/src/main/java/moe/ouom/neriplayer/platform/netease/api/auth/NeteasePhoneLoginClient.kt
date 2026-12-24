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
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto
import org.json.JSONException
import org.json.JSONObject

private const val NETEASE_PHONE_LOG_TAG = "NERI-NeteasePhoneLogin"
private const val NETEASE_SUCCESS_CODE = 200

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

internal fun buildNeteasePasswordLoginParams(phone: NeteasePhoneNumber, password: String): Map<String, Any> =
    buildNeteaseHashedPasswordLoginParams(phone, NeteaseCrypto.md5Hex(password))
