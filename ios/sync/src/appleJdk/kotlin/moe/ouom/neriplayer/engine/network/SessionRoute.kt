package moe.ouom.neriplayer.engine.network

import kotlin.concurrent.Volatile
import moe.ouom.neriplayer.kmp.jdk.synchronized
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_time

/** 自定义代理和加密解析由系统对整个应用生效；不走系统代理只能逐个会话说，所以每个会话建立前都经过这里 */
object SessionRoute {
    /** 只影响之后建立的会话 */
    @Volatile
    var bypassesSystemProxy: Boolean = false
        set(value) {
            field = value
            generation++
        }

    /** 网络设置每应用一次就加一，留着没用完的旧连接不会再拿来用 */
    @Volatile
    internal var generation: Int = 0
        private set

    fun apply(configuration: NSURLSessionConfiguration) {
        if (bypassesSystemProxy) configuration.connectionProxyDictionary = emptyMap<Any?, Any?>()
    }
}

/**
 * 一直留着用的会话。系统没有办法让会话丢掉开着的连接（清空和重置都试过，照样沿用），所以网络设置变了以后，下一次用时另建一个
 */
class RoutedSession(private val make: () -> NSURLSession) {
    private var session: NSURLSession? = null
    private var generation = 0

    /** 每次请求前取一次，不要存起来 */
    fun current(): NSURLSession = synchronized(this) {
        val latest = SessionRoute.generation
        session?.takeIf { generation == latest }?.let { return it }
        session?.let(::retire)
        make().also {
            session = it
            generation = latest
        }
    }

    /** 收掉的会话不能再接新请求，刚取走还没用上的要留点时间；已经开始的都会做完 */
    private fun retire(old: NSURLSession) =
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, GRACE_NS), dispatch_get_global_queue(0, 0u)) { old.finishTasksAndInvalidate() }

    private companion object {
        const val GRACE_NS = 30_000_000_000L
    }
}
