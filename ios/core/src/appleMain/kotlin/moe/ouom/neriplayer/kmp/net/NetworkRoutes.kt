package moe.ouom.neriplayer.kmp.net

import moe.ouom.neriplayer.engine.network.NetworkRules
import moe.ouom.neriplayer.engine.network.RoutedSession
import moe.ouom.neriplayer.engine.network.SessionRoute
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration

/** 代理和加密解析的规则，给界面用 */
object NetworkRoutes {
    val rules: NetworkRules = NetworkRules

    /** 不走系统代理，只影响之后建立的会话 */
    var bypassesSystemProxy: Boolean by SessionRoute::bypassesSystemProxy

    fun prepare(configuration: NSURLSessionConfiguration) = SessionRoute.apply(configuration)

    /** 一直留着用的会话由它来建，换了代理马上生效 */
    fun session(make: () -> NSURLSession): RoutedSession = RoutedSession(make)
}
