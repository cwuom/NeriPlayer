package moe.ouom.neriplayer.platform.netease.api.auth

import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginChannel
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginCheckResult
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginSession
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseYdDeviceSnapshot

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds

private const val NETEASE_QR_UNIKEY_PATH = "/weapi/login/qrcode/unikey"
private const val NETEASE_QR_CHECK_PATH = "/weapi/login/qrcode/client/login"
private const val NETEASE_REFRESH_TOKEN_COOKIE = "MUSIC_U"

/** 等易盾设备令牌的上限，超过就改用不需要它的客户端接口，别让用户对着空白页干等 */
private const val NETEASE_QR_DEVICE_SNAPSHOT_BUDGET_MS = 20_000L

internal fun buildNeteaseQrAccountParams(csrf: String): Map<String, Any> {
    return linkedMapOf<String, Any>("noCheckToken" to true).apply {
        if (csrf.isNotBlank()) {
            put("csrf_token", csrf)
        }
    }
}

internal fun mergeNeteaseQrCredentialCookies(
    cookies: Map<String, String>,
    refreshToken: String
): Map<String, String> {
    val merged = linkedMapOf<String, String>()
    cookies.forEach { (key, value) ->
        if (key.isNotBlank() && value.isNotBlank()) {
            merged[key] = value
        }
    }
    if (merged[NETEASE_REFRESH_TOKEN_COOKIE].isNullOrBlank() && refreshToken.isNotBlank()) {
        merged[NETEASE_REFRESH_TOKEN_COOKIE] = refreshToken
    }
    return merged
}

class NeteaseQrLoginClient(
    context: Context
) {
    private val ydDeviceTokenProvider = NeteaseYdDeviceTokenProvider(context)
    private val transport = NeteaseWebLoginTransport()
    private var appDevice = NeteaseQrAppDevice()

    fun reset() {
        transport.reset()
    }

    fun currentCookies(): Map<String, String> = transport.currentCookies()

    /** 页面重建后把上一张二维码用的 Cookie 放回来，接着查它的状态 */
    fun restoreCookies(cookies: Map<String, String>) {
        transport.seedCookieStoreFromSnapshot(cookies)
        // 客户端接口的码绑在取码时的设备号上，接着查也得用同一个
        cookies[NETEASE_QR_APP_DEVICE_COOKIE]?.takeIf { it.isNotBlank() }?.let { appDevice = NeteaseQrAppDevice(it) }
    }

    /**
     * 先按 [preferred] 的接口生成二维码，不行就换另一套。
     *
     * 网页端接口要先在 WebView 里跑出易盾设备令牌，网络慢或 WebView 不可用时拿不到；
     * 没有令牌的码扫了也容易被拒，所以这种情况直接改用不需要令牌的客户端接口
     */
    @Throws(IOException::class)
    suspend fun createSession(
        preferred: NeteaseQrLoginChannel = NeteaseQrLoginChannel.WEB
    ): NeteaseQrLoginSession {
        NPLogger.d(NETEASE_QR_LOG_TAG, "Create QR session start preferred=$preferred")
        val first = try {
            createSessionOn(preferred, isLastResort = false)
        } catch (error: IOException) {
            NPLogger.w(NETEASE_QR_LOG_TAG, "Create QR session failed on $preferred, trying the other channel", error)
            null
        }
        if (first != null) return first
        transport.reset()
        return createSessionOn(preferred.other(), isLastResort = true)
            ?: throw IOException("Failed to create QR login session")
    }

    /** 返回 null 表示这套接口现在不适合用（网页端没拿到设备令牌），调用方换另一套 */
    private suspend fun createSessionOn(
        channel: NeteaseQrLoginChannel,
        isLastResort: Boolean
    ): NeteaseQrLoginSession? = when (channel) {
        NeteaseQrLoginChannel.WEB -> createWebSession(requireDeviceToken = !isLastResort)
        NeteaseQrLoginChannel.APP -> createAppSession()
    }

    private suspend fun createWebSession(requireDeviceToken: Boolean): NeteaseQrLoginSession? {
        // 令牌最多要等几十秒，先等它再取码，免得二维码还没显示出来就已经耗掉一截有效期
        val deviceSnapshot = deviceSnapshotOrEmpty()
        if (requireDeviceToken && deviceSnapshot.token.isBlank()) {
            NPLogger.w(NETEASE_QR_LOG_TAG, "No ydDevice token, skip the web channel")
            return null
        }
        val json = transport.executeWeApiJsonPost(
            path = NETEASE_QR_UNIKEY_PATH,
            params = mapOf(
                "type" to 1,
                "noCheckToken" to true
            )
        )
        val key = json.readUnikey()
        transport.seedCookieStoreFromSnapshot(deviceSnapshot.cookies)
        val chainId = createLoginChainId(deviceSnapshot.sDeviceId)
        val ydDeviceToken = deviceSnapshot.token
        NPLogger.d(
            NETEASE_QR_LOG_TAG,
            "Create web QR session success key=${key.redactedKey()} chainId=$chainId " +
                "ydDeviceTokenLength=${ydDeviceToken.length} seedCookieKeys=${deviceSnapshot.cookies.keys}"
        )
        return NeteaseQrLoginSession(
            key = key,
            chainId = chainId,
            ydDeviceToken = ydDeviceToken,
            seedCookieKeys = deviceSnapshot.cookies.keys,
            qrContent = buildScanLoginUrl(key, chainId)
        )
    }

    private suspend fun deviceSnapshotOrEmpty(): NeteaseYdDeviceSnapshot = try {
        withTimeoutOrNull(NETEASE_QR_DEVICE_SNAPSHOT_BUDGET_MS.milliseconds) {
            ydDeviceTokenProvider.getSnapshot()
        } ?: NeteaseYdDeviceSnapshot()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(NETEASE_QR_LOG_TAG, "Failed to prepare ydDevice snapshot", error)
        NeteaseYdDeviceSnapshot()
    }

    private fun createAppSession(): NeteaseQrLoginSession {
        val device = NeteaseQrAppDevice()
        appDevice = device
        transport.seedCookieStoreFromSnapshot(device.cookies())
        val raw = transport.executeEApiPost(
            NETEASE_QR_APP_UNIKEY_PATH,
            device.unikeyParams(System.currentTimeMillis())
        ).text
        val key = raw.toLoginJson().readUnikey()
        NPLogger.d(NETEASE_QR_LOG_TAG, "Create app QR session success key=${key.redactedKey()}")
        return NeteaseQrLoginSession(
            key = key,
            chainId = "",
            ydDeviceToken = "",
            seedCookieKeys = device.cookies().keys,
            qrContent = buildNeteaseQrAppLoginUrl(key),
            channel = NeteaseQrLoginChannel.APP
        )
    }

    @Throws(IOException::class)
    fun checkLogin(session: NeteaseQrLoginSession): NeteaseQrLoginCheckResult {
        NPLogger.d(
            NETEASE_QR_LOG_TAG,
            "Poll QR status channel=${session.channel} key=${session.key.redactedKey()} " +
                "chainId=${session.chainId} ydDeviceTokenLength=${session.ydDeviceToken.length}"
        )
        val result = when (session.channel) {
            NeteaseQrLoginChannel.WEB -> transport.executeWeApiPost(
                path = NETEASE_QR_CHECK_PATH,
                params = mapOf(
                    "type" to 1,
                    "noCheckToken" to true,
                    "key" to session.key,
                    "ydDeviceToken" to session.ydDeviceToken
                ),
                headers = mapOf(
                    "x-loginmethod" to "QrCode",
                    "x-login-chain-id" to session.chainId
                )
            )
            NeteaseQrLoginChannel.APP -> transport.executeEApiPost(
                NETEASE_QR_APP_CHECK_PATH,
                appDevice.checkParams(session.key, System.currentTimeMillis())
            )
        }
        val json = result.text.toLoginJson()
        val code = json.optInt("code", -1)
        NPLogger.d(
            NETEASE_QR_LOG_TAG,
            "Poll QR response code=$code message=${json.readMessage()} " +
                "refreshTokenLength=${result.refreshToken.length} cookieKeys=${currentCookies().keys}"
        )
        if (code == 803) {
            val verifiedCookies = transport.verifyConfirmedLogin(result.refreshToken)
            NPLogger.d(
                NETEASE_QR_LOG_TAG,
                "Poll QR confirmed verifiedCookieKeys=${verifiedCookies.keys}"
            )
            val cookies = verifiedCookies.ifEmpty { currentCookies() }
            return NeteaseQrLoginCheckResult(
                code = code,
                message = json.readMessage(),
                cookies = if (session.channel == NeteaseQrLoginChannel.APP) {
                    appDevice.withoutDeviceCookies(cookies)
                } else {
                    cookies
                }
            )
        }
        return NeteaseQrLoginCheckResult(
            code = code,
            message = json.readMessage()
        )
    }

    /** 被拦截时拿到的可能是一页 HTML，转成 IOException 交给上层按网络抖动处理 */
    private fun String.toLoginJson(): JSONObject = try {
        JSONObject(this)
    } catch (_: JSONException) {
        throw IOException("NetEase QR login response is not JSON ($length chars)")
    }

    private fun JSONObject.readUnikey(): String {
        val code = optInt("code", -1)
        val key = optString("unikey").trim()
        if (code != 200 || key.isBlank()) {
            throw IOException(readMessage().ifBlank { "Failed to create QR login session, code=$code" })
        }
        return key
    }

    private fun createLoginChainId(sDeviceId: String): String {
        val randomPart = (Math.random() * 1_000_000).toInt()
        val deviceId = sDeviceId.ifBlank { "unknown-$randomPart" }
        return "v1_${deviceId}_web_login_${System.currentTimeMillis()}"
    }

    private fun buildScanLoginUrl(key: String, chainId: String): String {
        val url = NETEASE_QR_ORIGIN.toHttpUrl()
            .newBuilder()
            .addPathSegments("st/platform/scanlogin")
            .addQueryParameter("codekey", key)
            .addQueryParameter("chainId", chainId)
            .addQueryParameter("hdw_device", "web")
            .addQueryParameter("hdw_appid", "web")
            .addQueryParameter("hitExp", "1")
            .build()
            .toString()
        NPLogger.d(
            NETEASE_QR_LOG_TAG,
            "Built scanlogin url key=${key.redactedKey()} chainId=$chainId"
        )
        return url
    }

    private fun JSONObject.readMessage(): String {
        return optString("message").ifBlank { optString("msg") }
    }

    private fun String.redactedKey(): String {
        if (length <= 8) {
            return this
        }
        return take(4) + "..." + takeLast(4)
    }
}
