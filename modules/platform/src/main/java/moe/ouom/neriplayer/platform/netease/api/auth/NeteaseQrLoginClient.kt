package moe.ouom.neriplayer.platform.netease.api.auth

import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginCheckResult
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginSession
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseYdDeviceSnapshot

import android.content.Context
import moe.ouom.neriplayer.common.logging.NPLogger
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.IOException

private const val NETEASE_QR_UNIKEY_PATH = "/weapi/login/qrcode/unikey"
private const val NETEASE_QR_CHECK_PATH = "/weapi/login/qrcode/client/login"
private const val NETEASE_REFRESH_TOKEN_COOKIE = "MUSIC_U"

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

    fun reset() {
        transport.reset()
    }

    fun currentCookies(): Map<String, String> = transport.currentCookies()

    @Throws(IOException::class)
    suspend fun createSession(): NeteaseQrLoginSession {
        NPLogger.d(NETEASE_QR_LOG_TAG, "Create QR session start")
        val json = transport.executeWeApiJsonPost(
            path = NETEASE_QR_UNIKEY_PATH,
            params = mapOf(
                "type" to 1,
                "noCheckToken" to true
            )
        )
        val code = json.optInt("code", -1)
        val key = json.optString("unikey").trim()
        if (code != 200 || key.isBlank()) {
            throw IOException(json.readMessage().ifBlank { "Failed to create QR login session, code=$code" })
        }
        val deviceSnapshot = runCatching { ydDeviceTokenProvider.getSnapshot() }
            .onFailure { error ->
                NPLogger.w(NETEASE_QR_LOG_TAG, "Failed to prepare ydDevice snapshot", error)
            }
            .getOrDefault(NeteaseYdDeviceSnapshot())
        transport.seedCookieStoreFromSnapshot(deviceSnapshot.cookies)
        val chainId = createLoginChainId(deviceSnapshot.sDeviceId)
        val ydDeviceToken = deviceSnapshot.token
        NPLogger.d(
            NETEASE_QR_LOG_TAG,
            "Create QR session success key=${key.redactedKey()} chainId=$chainId " +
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

    @Throws(IOException::class)
    fun checkLogin(session: NeteaseQrLoginSession): NeteaseQrLoginCheckResult {
        NPLogger.d(
            NETEASE_QR_LOG_TAG,
            "Poll QR status key=${session.key.redactedKey()} chainId=${session.chainId} " +
                "ydDeviceTokenLength=${session.ydDeviceToken.length}"
        )
        val result = transport.executeWeApiPost(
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
        val json = JSONObject(result.text)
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
            return NeteaseQrLoginCheckResult(
                code = code,
                message = json.readMessage(),
                cookies = verifiedCookies.ifEmpty { currentCookies() }
            )
        }
        return NeteaseQrLoginCheckResult(
            code = code,
            message = json.readMessage()
        )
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
