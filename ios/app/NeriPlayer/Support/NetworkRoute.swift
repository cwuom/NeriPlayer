import Foundation
import NeriCore
import Network
import os

/// 连接怎么走。代理和解析服务存地址，留空表示不用
struct NetworkSettings: Codable, Equatable {
    var proxy = ""
    var resolver = ""
    var bypassesSystemProxy = false

    var route: SyncProxyRoute? { proxy.isEmpty ? nil : NetworkRoute.rules.savedProxy(uri: proxy) }
    var dns: SyncEncryptedDns? { resolver.isEmpty ? nil : NetworkRoute.rules.resolver(url: resolver) }
}

/// 让整个应用的连接走自定义代理、用加密解析。系统按这里的设置处理核心、播放、下载和图片的每一条新连接
enum NetworkRoute {
    static let rules = NetworkRoutes.shared.rules
    /// 本机和同一个网络里的设备不经过代理，外面的代理多半连不到家里的音乐服务器
    private static let direct = ["localhost", "127.0.0.1", "::1", "local", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16"]

    /// 后台下载和网页登录在别的进程里连接，要单独交代一遍
    nonisolated static var proxies: [ProxyConfiguration] { chosen.withLock { $0 } }
    private nonisolated static let chosen = OSAllocatedUnfairLock(initialState: [ProxyConfiguration]())

    static func apply(_ settings: NetworkSettings) {
        let route = settings.route
        let proxies = route.flatMap(configuration).map { [$0] } ?? []
        chosen.withLock { $0 = proxies }
        let context = NWParameters.PrivacyContext.default
        context.proxyConfigurations = proxies
        if let dns = settings.dns, let url = URL(string: dns.url) {
            let servers = dns.servers.map { NWEndpoint.hostPort(host: .init($0), port: 443) }
            context.requireEncryptedNameResolution(true, fallbackResolver: .https(url, serverAddresses: servers))
        } else {
            context.requireEncryptedNameResolution(false, fallbackResolver: nil)
        }
        context.flushCache()
        // 自定义代理优先，两个都开时不能把它也绕过去
        NetworkRoutes.shared.bypassesSystemProxy = settings.bypassesSystemProxy && route == nil
        AppLog.app.notice("network route: proxy \(route == nil ? "none" : (route!.isSocks ? "socks" : "http"), privacy: .public), dns \(settings.dns == nil ? "system" : "https", privacy: .public)")
    }

    /// 每个会话建立之前调用一次；一直留着用的还要由 `NetworkRoutes.session` 来建
    nonisolated static func prepare(_ configuration: URLSessionConfiguration) { NetworkRoutes.shared.prepare(configuration: configuration) }

    private static func configuration(_ route: SyncProxyRoute) -> ProxyConfiguration? {
        guard let port = NWEndpoint.Port(rawValue: UInt16(clamping: route.port)) else { return nil }
        let endpoint = NWEndpoint.hostPort(host: .init(route.host), port: port)
        var proxy = route.isSocks ? ProxyConfiguration(socksv5Proxy: endpoint) : ProxyConfiguration(httpCONNECTProxy: endpoint)
        proxy.excludedDomains = direct
        return proxy
    }
}
