package moe.ouom.neriplayer.platform.bilibili.api.client

import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import org.json.JSONObject

/**
 * 多页接口的聚合结果
 *
 * [missingPages] 是请求失败或因风控没有再请求的分页数, 大于 0 时 [items] 只是部分内容
 * [failure] 是没拿到的原因, 碰到过风控时一定是风控那次
 * [unfinished] 表示该读的都读到了, 但平台说后面还有而又没能读到头, 不能据此认定别的都不在
 */
data class BiliPagedItems<T>(
    val items: List<T>,
    val missingPages: Int = 0,
    val failure: Throwable? = null,
    val unfinished: Boolean = false
) {
    val isComplete: Boolean
        get() = missingPages == 0 && !unfinished
}

class BiliHttpStatusException(
    val statusCode: Int
) : IOException("HTTP $statusCode")

private const val MAX_BILI_ERROR_RESPONSE_CHARS = 4096

/**
 * HTTP 200 但业务码失败时留一行，原样返回响应
 *
 * 部分接口失败时调用方会按空列表处理；错误响应都很短，大响应不再多解析一次
 */
internal fun logBiliRejection(path: String, response: String): String {
    if (response.length > MAX_BILI_ERROR_RESPONSE_CHARS) return response
    try {
        val root = JSONObject(response)
        val code = root.optInt("code", 0)
        if (code != 0) {
            NPLogger.w("NERI-BiliClient", "业务码失败: path=$path, code=$code, message=${root.optString("message").take(160)}")
        }
    } catch (_: Exception) {
        NPLogger.w("NERI-BiliClient", "响应不是 JSON: path=$path, chars=${response.length}")
    }
    return response
}
