package moe.ouom.neriplayer.engine.network

import kotlin.concurrent.Volatile
import platform.Foundation.NSURLSessionConfiguration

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
