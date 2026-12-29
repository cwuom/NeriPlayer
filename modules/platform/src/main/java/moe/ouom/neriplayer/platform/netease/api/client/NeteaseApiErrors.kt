package moe.ouom.neriplayer.platform.netease.api.client

import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseAbroadCipher
import org.json.JSONException
import org.json.JSONObject

/** 业务码不是 200 时抛出，避免把风控、限流当成“没有结果” */
open class NeteaseApiException(
    val code: Int,
    val serverMessage: String?
) : IOException(
    "NetEase API returned code=$code" + serverMessage?.takeIf(String::isNotBlank)?.let { ": $it" }.orEmpty()
)

/** 网关按出口 IP 信誉拦截（典型是 -462）；官方验证页只能在网易云客户端内完成，只能换网络 */
class NeteaseRiskControlException(
    code: Int,
    serverMessage: String?
) : NeteaseApiException(code, serverMessage)

/** 官方客户端交给验证码/限流处理的业务码，短时间内重试只会延长限制 */
class NeteaseThrottledException(
    code: Int,
    serverMessage: String?
) : NeteaseApiException(code, serverMessage)

private val NETEASE_THROTTLED_CODES = setOf(405, 406, 408, 415, 416)
private const val NETEASE_SUCCESS_CODE = 200

/** 缺少 code 字段时沿用旧逻辑按成功处理，由调用方按结果结构判断 */
fun neteaseApiFailureOrNull(root: JSONObject): NeteaseApiException? {
    if (!root.has("code")) return null
    val code = root.optInt("code", Int.MIN_VALUE)
    if (code == NETEASE_SUCCESS_CODE) return null
    val data = root.optJSONObject("data")
    val message = root.optNonBlankString("message")
        ?: root.optNonBlankString("msg")
        ?: data?.optNonBlankString("blockText")?.trim()
    return when (code) {
        in NETEASE_RISK_CONTROL_CODES -> NeteaseRiskControlException(code, message)
        in NETEASE_THROTTLED_CODES -> NeteaseThrottledException(code, message)
        else -> NeteaseApiException(code, message)
    }
}

/** 平台不想再答这台设备的话，换个歌单问也是一样；要登录、没有这个歌单之类的只管问的那一个 */
fun Throwable.isNeteaseRefusal(): Boolean =
    this is NeteaseRiskControlException || this is NeteaseThrottledException || (this is IOException && message.orEmpty().startsWith("HTTP 4"))

private const val MAX_NETEASE_ERROR_RESPONSE_CHARS = 4096

/**
 * HTTP 200 但业务码失败时留一行，原样返回响应
 *
 * 错误响应都很短，只解析短响应，避免给每个大歌单多做一次 JSON 解析
 */
internal fun logNeteaseRejection(path: String, response: String): String {
    if (response.length > MAX_NETEASE_ERROR_RESPONSE_CHARS) return response
    val failure = try {
        neteaseApiFailureOrNull(JSONObject(response))
    } catch (_: JSONException) {
        null
    }
    if (failure != null) {
        NPLogger.w(
            "NERI-NeteaseClient",
            "business code rejected: path=$path, code=${failure.code}, " +
                "riskControl=${failure is NeteaseRiskControlException}, throttled=${failure is NeteaseThrottledException}, " +
                "message=${failure.serverMessage?.take(160)}"
        )
    }
    return response
}

/**
 * 海外出口拿到的搜索结果是加密字符串，解开后替换回 result，其他响应原样返回
 */
@Throws(IOException::class)
fun decodeNeteaseAbroadSearchResponse(raw: String): String {
    val root = try {
        JSONObject(raw)
    } catch (_: JSONException) {
        return raw
    }
    // 风控、限流时 result 可能仍是密文，先交给调用方按业务码报错
    if (neteaseApiFailureOrNull(root) != null) return raw
    val encrypted = root.opt("result") as? String ?: return raw
    if (!root.optBoolean("abroad", false) && !encrypted.looksLikeHexPayload()) return raw
    NPLogger.d("NERI-NeteaseClient", "abroad search result is encrypted, decrypting: chars=${encrypted.length}")
    val decrypted = NeteaseAbroadCipher.decryptSearchResult(encrypted)
    val result = try {
        JSONObject(decrypted)
    } catch (error: JSONException) {
        throw IOException("NetEase abroad search result is not a JSON object", error)
    }
    return root.put("result", result).toString()
}

// 网页端 cloudsearch 未登录时只回 {"code":50000005}，带齐设备 Cookie 也一样（2026-12 实测）；
// PC 客户端的 eapi cloudsearch 匿名可用、结果结构相同
private const val NETEASE_WEB_SEARCH_LOGIN_REQUIRED_CODE = 50000005

internal fun isNeteaseWebSearchLoginRequired(response: String): Boolean = try {
    JSONObject(response).optInt("code") == NETEASE_WEB_SEARCH_LOGIN_REQUIRED_CODE
} catch (_: JSONException) {
    false
}

private fun String.looksLikeHexPayload(): Boolean =
    length >= 128 && length % 128 == 0 && all { Character.digit(it, 16) >= 0 }

private fun JSONObject.optNonBlankString(name: String): String? =
    if (isNull(name)) null else optString(name).takeIf(String::isNotBlank)
