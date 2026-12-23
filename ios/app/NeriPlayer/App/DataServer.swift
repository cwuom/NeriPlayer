import Foundation
import NeriCore
import Network

/// 局域网 MCP 的端口和范围。不会跟着应用自动开
struct DataServerSettings: Codable, Equatable {
    var port = Int(ListeningDataServer.companion.DEFAULT_PORT)
    var usbOnly = false
}

/// 让电脑上的 AI 工具查听歌统计。协议和安卓是同一份代码，这里管什么时候开、令牌存在哪
@Observable final class DataServer {
    enum Problem { case offline, failed }

    private(set) var address: String?
    private(set) var isStarting = false
    private(set) var problem: Problem?

    @ObservationIgnored private let core: ListeningDataServer
    @ObservationIgnored private let vault: KeychainVault
    @ObservationIgnored private var opened: (host: String, port: Int)?
    @ObservationIgnored private var watching: Task<Void, Never>?
    /// 每停一次加一，正在开的那次开好以后就知道已经不要了
    @ObservationIgnored private var stops = 0

    init(core: ListeningDataServer, vault: KeychainVault = KeychainVault(service: "moe.ouom.neriplayer.listening-data")) {
        (self.core, self.vault) = (core, vault)
    }

    private static let entry = "token"
    var token: String { vault.read(name: Self.entry) ?? resetToken() }

    /// 换掉以后，用旧令牌的工具马上连不上
    @discardableResult func resetToken() -> String {
        let fresh = UUID().uuidString.lowercased()
        vault.write(name: Self.entry, value: fresh)
        return fresh
    }

    func start(_ settings: DataServerSettings) async {
        guard address == nil, !isStarting else { return }
        (isStarting, problem) = (true, nil)
        defer { isStarting = false }
        let run = stops
        guard let host = settings.usbOnly ? ListeningDataServer.companion.LOOPBACK : try? await core.lanAddress(), !host.isEmpty else {
            problem = .offline
            return
        }
        guard run == stops else { return }
        _ = token
        if await open(host, settings.port), !settings.usbOnly { watch() }
    }

    func stop() {
        stops += 1
        watching?.cancel()
        (watching, opened, address) = (nil, nil, nil)
        core.stop()
    }

    /// 没在放歌时切到后台，系统会收走端口，回来要重新开
    func resume() async {
        guard let opened, !isStarting else { return }
        await open(opened.host, opened.port)
    }

    @discardableResult private func open(_ host: String, _ port: Int) async -> Bool {
        // 钥匙串读不出来时给一个谁也不知道的令牌，不能变成不用令牌
        let read: @Sendable () -> String = { [vault] in vault.read(name: "token") ?? UUID().uuidString }
        let run = stops
        do {
            let ready = try await core.start(host: host, port: Int32(port), token: read)
            // 开的工夫用户又关了
            guard run == stops else {
                core.stop()
                return false
            }
            (address, opened) = (ready, (host, port))
            return true
        } catch {
            guard run == stops else { return false }
            stop()
            problem = .failed
            return false
        }
    }

    /// 换了网络就停下，不能让服务悄悄出现在另一个网络里
    private func watch() {
        watching?.cancel()
        watching = Task { [weak self] in
            for await _ in NWPathMonitor() {
                guard let self, let opened else { return }
                if (try? await core.lanAddress()) != opened.host {
                    stop()
                    problem = .offline
                    return
                }
            }
        }
    }
}
