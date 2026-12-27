import Observation

/// 哪个账号订阅了哪档播客，最近一次知道的。几个页签开着同一档时一起变
@Observable
final class PodcastSubscriptions {
    /// 可能变了几次，媒体库里的那一栏跟着重取
    private(set) var edits = 0
    private var known: [String: Bool] = [:]
    /// 正等平台点头的
    private var waiting: Set<String> = []
    @ObservationIgnored private var turns: [String: Int] = [:]

    private func key(_ podcast: String, _ account: String) -> String { "\(account)-\(podcast)" }

    func isOn(_ podcast: String, for account: String) -> Bool? { known[key(podcast, account)] }
    func isWaiting(_ podcast: String, for account: String) -> Bool { waiting.contains(key(podcast, account)) }

    /// 去问平台之前先记下现在是第几次，回来时交给 `learn`
    func turn(_ podcast: String, for account: String) -> Int { turns[key(podcast, account)] ?? 0 }

    /// 平台说订阅了没有。问的时候用户又按过，或者正在改，那份回答就旧了
    func learn(_ isOn: Bool, _ podcast: String, for account: String, asked turn: Int) {
        let key = key(podcast, account)
        guard turn == turns[key] ?? 0, !waiting.contains(key) else { return }
        if let old = known[key], old != isOn { edits += 1 }
        known[key] = isOn
    }

    /// 先按下去再等平台点头，没成就退回来
    func change(_ podcast: String, for account: String, to isOn: Bool, _ ask: () async throws -> Void) async throws {
        let key = key(podcast, account), old = known[key] ?? !isOn
        guard waiting.insert(key).inserted else { return }
        known[key] = isOn
        turns[key, default: 0] += 1
        defer {
            waiting.remove(key)
            turns[key, default: 0] += 1
            // 没等到回答的也可能已经改成了，让列表自己去看一眼
            edits += 1
        }
        do { try await ask() } catch {
            known[key] = old
            throw error
        }
    }
}
