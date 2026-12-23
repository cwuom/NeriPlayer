package moe.ouom.neriplayer.common.logging

/** 共用代码沿用安卓的日志名字；iOS 上只在调试时接上 [sink]，平时什么都不记 */
object NPLogger {
    var sink: ((level: Char, tag: String, message: String) -> Unit)? = null

    fun d(tag: String, message: String) = write('D', tag, message, null)
    fun i(tag: String, message: String) = write('I', tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = write('W', tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = write('E', tag, message, error)

    fun fallback(tag: String, message: String, error: Throwable? = null) = write('W', tag, message, error)

    private fun write(level: Char, tag: String, message: String, error: Throwable?) {
        sink?.invoke(level, tag, if (error == null) message else "$message (${error::class.simpleName}: ${error.message})")
    }
}
