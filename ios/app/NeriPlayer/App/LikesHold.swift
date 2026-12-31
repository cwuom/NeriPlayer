import CryptoKit
import Foundation
import NeriCore

/// 红心两边一对就改了云端，撤销导入也换不回来。导入和撤销的时候先不对，等“撤销”的提示过去再说
final class LikesHold {
    private let wait: Duration
    private let onStart: @MainActor () -> Void
    private let onEnd: @MainActor () async -> Void
    private var timer: Task<Void, Never>?
    private var works = 0
    /// 导入换上来、没能换回去的账号。记在磁盘上，重启以后也不照着它们去对，等它们都退出了再放开
    private(set) var strangers: Set<String> { didSet { store?.set(strangers.isEmpty ? nil : strangers.sorted(), forKey: Self.key) } }
    private let store: UserDefaults?
    private static let key = "undo.strangers"
    private var waiting: [CheckedContinuation<Void, Never>] = []

    init(wait: Duration = .seconds(10), store: UserDefaults? = nil, onStart: @escaping @MainActor () -> Void = {}, onEnd: @escaping @MainActor () async -> Void) {
        self.wait = wait
        self.store = store
        strangers = Set(store?.stringArray(forKey: Self.key) ?? [])
        self.onStart = onStart
        self.onEnd = onEnd
    }

    var isStuck: Bool { !strangers.isEmpty }
    var isOn: Bool { timer != nil || works > 0 || isStuck }

    /// 从现在算起再等一会儿
    func start() {
        if !isOn { onStart() }
        timer?.cancel()
        timer = Task {
            try? await Task.sleep(for: wait)
            guard !Task.isCancelled else { return }
            timer = nil
            if works == 0, !isStuck { await onEnd() }
        }
    }

    /// 换账号可能要等正在跑的同步，多久都等它做完，再从那时算起
    func during(_ work: () async throws -> Void) async rethrows {
        if !isOn { onStart() }
        works += 1
        defer {
            start()
            works -= 1
            if works == 0 {
                for item in waiting { item.resume() }
                waiting = []
            }
        }
        try await work()
    }

    /// 把账号换回去，`added` 是导入时换上来的，`earlier` 是更早一次导入没能换回去、这次会跟着回来的。
    /// 没能全换回来就一直停着，再来一次做成了，或者它们都退出了才放开
    func takeBack(_ added: Set<String>, earlier: Set<String> = [], signedIn: () -> Set<String>, _ rewind: () async throws -> Void) async throws {
        defer { strangers.formIntersection(signedIn()) }
        try await during {
            // 动手之前先都记下，换到一半应用就被关掉也一样停着。要等同步停了再记，记早了会以为早就停着
            strangers.formUnion(added.union(earlier))
            try await rewind()
        }
        strangers.subtract(added)
    }

    /// 导入成功以后调用，`chosen` 是文件里带着的，用户自己要用它们了。文件里没有的那几个还是别人的，接着停
    func release(_ chosen: Set<String>, signedIn: Set<String>) { strangers = strangers.intersection(signedIn).subtracting(chosen) }

    /// 启动时调用，上次没换完的接着停
    func resume() { if isStuck { onStart() } }

    /// 登录、退出以后调用。退出过的再登录，就是用户自己要用它了。正在换账号时不算，有的马上就会回来，换完了自己会再看一遍
    func settle(with signedIn: Set<String>) {
        guard isStuck, works == 0, !strangers.isSubset(of: signedIn) else { return }
        strangers.formIntersection(signedIn)
        if !isOn { Task { await onEnd() } }
    }

    /// 等正在换的账号换完
    func settled() async {
        while works > 0 { await withCheckedContinuation { waiting.append($0) } }
    }
}

extension MusicCore {
    /// 现在登录着的账号、服务器和连着的同步。只用来认是不是同一个，存下的看不出是谁
    var signedIn: Set<String> { signedIn(from: nil) }

    /// 给了 `restored` 时只算那次导入带来的
    func signedIn(from restored: RestoredLogins?) -> Set<String> {
        let now = currentAccounts
        let people = zip(PlatformLogins.shared.names, [("netease", now.netease), ("bilibili", now.bilibili), ("youtube", now.youtube)])
            .filter { key, _ in restored?.platforms.contains(key) ?? true }
            .compactMap { _, person in person.1.map { [person.0, $0.userId] } }
        let servers = now.servers.filter { restored?.servers.contains($0.id) ?? true }.map { ["server", $0.id, $0.address, $0.username] }
        // 只剩地址、连不上的不能和填好登录的算成同一个，不然导入时补上的令牌看不出来
        let targets = sync.currentConnections.filter { restored?.targets.contains($0.target.name) ?? true }
            .map { ["sync", $0.target.name, $0.title, $0.username, $0.folder] + ($0.hasLogin ? [] : ["address only"]) }
        return Set((people + servers + targets).map { parts in
            SHA256.hash(data: Data(parts.joined(separator: "\n").utf8)).map { String(format: "%02x", $0) }.joined()
        })
    }
}
