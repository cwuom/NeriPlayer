package moe.ouom.neriplayer.kmp.app

import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException

/** 填好了正在等服务器回答的一页。点了取消就 [close]，之后才来的回答不再算数 */
class OpenForm {
    @Volatile
    private var isClosed = false

    fun close() {
        isClosed = true
    }

    internal fun ensureOpen() {
        if (isClosed) throw CancellationException("the form was closed")
    }
}
