package moe.ouom.neriplayer.kmp.net

import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.kmp.mod.ModTrouble

enum class ErrorKind {
    /** 没有网络或连不上服务器 */
    OFFLINE,
    TIMEOUT,
    /** 需要先登录，或登录已经失效 */
    LOGIN_REQUIRED,
    /** 会员或付费歌曲 */
    PURCHASE_REQUIRED,
    /** 没有版权或内容已下架 */
    UNAVAILABLE,
    /** 平台判定请求过于频繁 */
    RATE_LIMITED,
    /** 服务器地址、用户名或密码不对 */
    BAD_CREDENTIALS,
    BAD_RESPONSE,
    STORAGE,
    /** 歌单名为空或太长 */
    NAME_INVALID,
    /** 已经有同名歌单，或用了系统歌单的名字 */
    NAME_TAKEN,
    /** 模组出的问题，说明在 [NeriException.trouble] 里 */
    MOD,
    UNKNOWN
}

/** 核心对外只抛这一种异常，界面按 [kind] 给出提示，[message] 只进日志 */
class NeriException(
    val kind: ErrorKind,
    message: String,
    cause: Throwable? = null,
    val trouble: ModTrouble? = null
) : Exception(message, cause)

internal fun Throwable.toNeriException(): NeriException =
    this as? NeriException ?: NeriException(ErrorKind.UNKNOWN, message ?: toString(), this)

/** 所有导出给 Swift 的挂起函数都经过这里，保证不会有未声明的异常越过语言边界 */
internal suspend inline fun <T> guarded(crossinline block: suspend () -> T): T = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Throwable) {
    throw error.toNeriException()
}

internal fun HttpResponse.requireSuccess(label: String): HttpResponse {
    if (isSuccessful) return this
    val kind = when (status) {
        401 -> ErrorKind.LOGIN_REQUIRED
        403, 404, 410 -> ErrorKind.UNAVAILABLE
        412, 429 -> ErrorKind.RATE_LIMITED
        else -> ErrorKind.BAD_RESPONSE
    }
    throw NeriException(kind, "$label: HTTP $status")
}
