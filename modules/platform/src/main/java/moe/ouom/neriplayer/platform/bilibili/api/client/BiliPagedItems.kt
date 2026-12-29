package moe.ouom.neriplayer.platform.bilibili.api.client

import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import org.json.JSONObject

/**
 * 多页接口的聚合结果
 *
 * [missingPages] 是没拿到的分页数, 大于 0 时 [items] 只是部分内容
 * [failure] 是没拿到的原因, 碰到过拒绝时一定是拒绝那次
 * [total] 是平台报过的最大总数, 没报过时是 0
 * [addsUp] 是平台原样的回答前后说得通, 说不通时 [items] 仍可以用, 只是不能据此断定少了什么
 */
data class BiliPagedItems<T>(
    val items: List<T>,
    val missingPages: Int = 0,
    val failure: Throwable? = null,
    val total: Int = 0,
    val addsUp: Boolean = missingPages == 0 && failure == null
) {
    val isComplete: Boolean
        get() = missingPages == 0

    /** 说得通, 而且报的总数一个不差都列出来了; 总数是 0 时平台也可能只是没给 */
    val listsAll: Boolean
        get() = addsUp && total > 0 && items.size == total
}

class BiliHttpStatusException(
    val statusCode: Int
) : IOException("HTTP $statusCode")

/** 平台答了话但业务码不是成功; 说成功却没给内容时 [code] 是 0 */
internal class BiliBusinessException(val code: Int, message: String) : IOException(message)

internal fun unreadableBiliAnswer(endpoint: String) = BiliBusinessException(0, "Bili $endpoint unreadable: code=0")

/** B 站嫌请求太多或可疑时给的 HTTP 状态码和业务码，再发只会更糟 */
private val HTTP_RISK_CONTROL = listOf(412, 429)
private val BUSINESS_RISK_CONTROL = listOf(-412, -352, -509, -799)
private const val CODE_NOT_SIGNED_IN = -101
private const val CODE_NO_PERMISSION = -403

/** 平台不想再答这台设备的话，问别的也是一样 */
fun Throwable.isBiliRefusal(): Boolean =
    (this is BiliHttpStatusException && statusCode in HTTP_RISK_CONTROL) ||
        (this is BiliBusinessException && (code in BUSINESS_RISK_CONTROL || code == CODE_NOT_SIGNED_IN))

/** 同一个接口再翻后面的页也不会给；没权限只管这一个收藏夹或合集 */
internal fun Throwable.endsBiliPaging(): Boolean =
    isBiliRefusal() || (this is BiliBusinessException && code == CODE_NO_PERMISSION)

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
