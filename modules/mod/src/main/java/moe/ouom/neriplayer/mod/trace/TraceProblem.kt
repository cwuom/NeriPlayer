package moe.ouom.neriplayer.mod.trace

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.ModRefusedException
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.runtime.ModCallException

/**
 * 没做成的原因
 *
 * 报错的原文可能带着网址、参数甚至整段请求，所以常见的只记代号；脚本自己抛出的一律不记原文，只记第几行，
 * 剩下的由 [plain] 去掉像网址和密钥的部分
 */
object TraceProblem {
    const val TIMEOUT = "@timeout"
    const val HOST = "@host"
    const val CONNECT = "@connect"
    const val SECURE = "@secure"
    const val ARGUMENTS = "@arguments"

    /** 联网的权限给了，但这个网站不在它说明过的名单里 */
    const val OUTSIDE = "@outside"

    /** 问了用户，用户没有同意 */
    const val DECLINED = "@declined"

    /** 用户没有点过它，它不能自己做 */
    const val UNASKED = "@unasked"

    /** 后面跟着第几行，不在入口脚本里时是 `文件:第几行`，不知道时没有 */
    const val SCRIPT = "@script"

    /** 后面跟着网站返回的状态码 */
    const val STATUS = "@status"
    private const val MAX_CHARS = 120
    private const val MAX_WORD_CHARS = 32
    private const val FIRST_BAD_STATUS = 400
    private val spaces = Regex("\\s+")

    internal fun of(error: Throwable): String? = when (error) {
        is CancellationException, is ModDeniedException -> null
        is ModRefusedException -> if (error.byUser) DECLINED else UNASKED
        is ModCallException -> SCRIPT + error.at?.let { ":${if (it.file == PackPaths.ENTRY) it.line else it}" }.orEmpty()
        is InterruptedIOException -> TIMEOUT
        is UnknownHostException -> HOST
        is ConnectException, is NoRouteToHostException -> CONNECT
        is SSLException -> SECURE
        is IOException -> error.message?.let(::plain)
        // 参数不对时，报错里会带上参数的原文
        else -> ARGUMENTS
    }

    internal fun resultOf(error: Throwable): TraceResult = when (error) {
        is ModDeniedException, is ModRefusedException -> TraceResult.Refused
        is CancellationException -> TraceResult.Cancelled
        else -> TraceResult.Failed
    }

    internal fun ofStatus(status: Int?): String? = if (status != null && status >= FIRST_BAD_STATUS) "$STATUS:$status" else null

    /** 带着这些符号的多半是网址或参数，太长的一串多半是密钥 */
    internal fun plain(message: String): String = message.lineSequence().first().take(MAX_CHARS * 2).split(spaces)
        .joinToString(" ") { word -> if (word.length > MAX_WORD_CHARS || word.any { it in "/?=&@\"{}" }) "…" else word }
        .take(MAX_CHARS)
}
