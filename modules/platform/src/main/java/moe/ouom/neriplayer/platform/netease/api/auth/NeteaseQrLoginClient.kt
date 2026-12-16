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

class NeteaseQrLoginClient internal constructor(
    private val rootTransport: NeteaseWebLoginTransport,
    private val deviceSnapshot: suspend () -> NeteaseYdDeviceSnapshot
) {
    constructor(context: Context) : this(
        rootTransport = NeteaseWebLoginTransport(),
        deviceSnapshot = NeteaseYdDeviceTokenProvider(context).let { provider -> { provider.getSnapshot() } }
    )

    /**
     * 一张二维码自己的请求环境。
     *
     * 每张码单独一份 Cookie：换码、换接口之后，上一张码还没返回的请求只会写进它自己那份，
     * 不会混进新码的轮询和账号校验里。[seeded] 是取码时由本端放进去的 Cookie，
     * 页面重建时只带这一部分走，服务端下发的 Cookie 不跨页面保存
     */
    private class Attempt(
        val transport: NeteaseWebLoginTransport,
        val seeded: Map<String, String>,
        val appDevice: NeteaseQrAppDevice? = null
    )

    private val attempts = LinkedHashMap<String, Attempt>()

    /** 丢掉所有二维码的请求环境；之后再查旧码会按请求失败处理 */
    fun reset() {
        synchronized(attempts) { attempts.clear() }
    }

    /** 页面重建后接着查 [session] 需要带上的 Cookie，只含取码时本端放进去的那些 */
    fun restorableCookies(session: NeteaseQrLoginSession): Map<String, String> =
        attemptOf(session)?.seeded.orEmpty().filterKeys { it != NETEASE_REFRESH_TOKEN_COOKIE }

    /**
     * 页面重建后把 [session] 的请求环境搭回来。
     * [cookies] 按取码时同样的方式放回去；客户端接口的码缺了设备号就没法接着查，返回 false
     */
    fun restoreSession(session: NeteaseQrLoginSession, cookies: Map<String, String>): Boolean {
        val seeded = cookies.filter { (name, value) ->
            name in session.seedCookieKeys && name != NETEASE_REFRESH_TOKEN_COOKIE && value.isNotBlank()
        }
        val appDevice = when (session.channel) {
            NeteaseQrLoginChannel.WEB -> null
            // 客户端接口的码绑在取码时的设备号上，接着查也得用同一个
            NeteaseQrLoginChannel.APP ->
                NeteaseQrAppDevice(seeded[NETEASE_QR_APP_DEVICE_COOKIE] ?: return false)
        }
        val transport = rootTransport.fork()
        transport.seedCookieStoreFromSnapshot(seeded)
        remember(session.key, Attempt(transport, seeded, appDevice))
        return true
    }

    private fun attemptOf(session: NeteaseQrLoginSession): Attempt? =
        synchronized(attempts) { attempts[session.key] }

    private fun remember(key: String, attempt: Attempt) {
        synchronized(attempts) { attempts[key] = attempt }
    }

    /**
     * 先按 [preferred] 的接口生成二维码，不行就换另一套；[excluded] 里的接口不会被换上去。
     *
     * 网页端接口要先在 WebView 里跑出易盾设备令牌，网络慢或 WebView 不可用时拿不到；
     * 没有令牌的码扫了也容易被拒，所以这种情况直接改用不需要令牌的客户端接口。
     * 某套接口刚被风控拒过时放进 [excluded]，免得另一套取码失败又退回去出一张注定被拒的码
     */
    @Throws(IOException::class)
    suspend fun createSession(
        preferred: NeteaseQrLoginChannel = NeteaseQrLoginChannel.WEB,
        excluded: Set<NeteaseQrLoginChannel> = emptySet()
    ): NeteaseQrLoginSession {
        val fallback = preferred.other().takeIf { it !in excluded }
        NPLogger.d(NETEASE_QR_LOG_TAG, "Create QR session start preferred=$preferred fallback=$fallback")
        if (fallback == null) {
            return createSessionOn(preferred, isLastResort = true)
                ?: throw IOException("Failed to create QR login session")
        }
        val first = try {
            createSessionOn(preferred, isLastResort = false)
        } catch (error: IOException) {
            NPLogger.w(NETEASE_QR_LOG_TAG, "Create QR session failed on $preferred, trying $fallback", error)
            null
        }
        return first
            ?: createSessionOn(fallback, isLastResort = true)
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
        val transport = rootTransport.fork()
        val key = transport.executeWeApiPost(
            path = NETEASE_QR_UNIKEY_PATH,
            params = mapOf(
                "type" to 1,
                "noCheckToken" to true
            )
        ).text.toLoginJson().readUnikey()
        transport.seedCookieStoreFromSnapshot(deviceSnapshot.cookies)
        remember(key, Attempt(transport, seeded = deviceSnapshot.cookies))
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
            deviceSnapshot()
        } ?: NeteaseYdDeviceSnapshot()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(NETEASE_QR_LOG_TAG, "Failed to prepare ydDevice snapshot", error)
        NeteaseYdDeviceSnapshot()
    }

    private fun createAppSession(): NeteaseQrLoginSession {
        val device = NeteaseQrAppDevice()
        val transport = rootTransport.fork()
        transport.seedCookieStoreFromSnapshot(device.cookies())
        val raw = transport.executeEApiPost(
            NETEASE_QR_APP_UNIKEY_PATH,
            device.unikeyParams(System.currentTimeMillis())
        ).text
        val key = raw.toLoginJson().readUnikey()
        remember(key, Attempt(transport, seeded = device.cookies(), appDevice = device))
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
        // 只在这张码自己的请求环境里查；环境已经被丢掉说明页面换了新码，这次结果没人要
        val attempt = attemptOf(session) ?: throw IOException("QR login session is no longer active")
        val transport = attempt.transport
        val appDevice = attempt.appDevice
        val result = when (appDevice) {
            null -> transport.executeWeApiPost(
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
            else -> transport.executeEApiPost(
                NETEASE_QR_APP_CHECK_PATH,
                appDevice.checkParams(session.key, System.currentTimeMillis())
            )
        }
        val json = result.text.toLoginJson()
        val code = json.optInt("code", -1)
        NPLogger.d(
            NETEASE_QR_LOG_TAG,
            "Poll QR response code=$code message=${json.readMessage()} " +
                "refreshTokenLength=${result.refreshToken.length} cookieKeys=${transport.currentCookies().keys}"
        )
        if (code == 803) {
            val verifiedCookies = transport.verifyConfirmedLogin(result.refreshToken)
            NPLogger.d(
                NETEASE_QR_LOG_TAG,
                "Poll QR confirmed verifiedCookieKeys=${verifiedCookies.keys}"
            )
            val cookies = verifiedCookies.ifEmpty { transport.currentCookies() }
            return NeteaseQrLoginCheckResult(
                code = code,
                message = json.readMessage(),
                cookies = appDevice?.withoutDeviceCookies(cookies) ?: cookies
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
