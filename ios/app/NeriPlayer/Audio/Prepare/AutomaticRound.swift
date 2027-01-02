import NeriCore

/// 充电时自动做的一轮：从最可能听到的歌开始，一次做一首
struct AutomaticRound {
    /// 每天自动做这么多首：不会一晚上取走太多流量，也不会让平台觉得异常
    static let dailyLimit = 100
    static let songLimit = 8_000

    let today: Int
    let log: () -> PrepareLog
    let remember: (_ song: String, _ items: [PrepareItem: String], _ failed: Bool) -> Void
    /// 现在该做哪几项，带着算它的版本
    let wanted: () async -> [PrepareItem: String]
    let mayStart: (Set<PrepareItem>) -> Bool
    /// 中途条件变了返回空，这首下次重来
    let prepare: (Song, Set<PrepareItem>) async -> PrepareOutcome?

    /// 全部看完，或者今天的份做完了，返回真
    func run(_ songs: () async -> [Song]) async -> Bool {
        var wanted = await wanted()
        guard !wanted.isEmpty else { return true }
        var seen: Set<String> = []
        for song in await songs() where !song.isStation && seen.insert(song.key).inserted {
            guard seen.count <= Self.songLimit, log().handled(on: today) < Self.dailyLimit else { return true }
            guard !log().missing(song.key, wanted: wanted, today: today).isEmpty else { continue }
            // 上一首可能刚好存满，再做会把听过的挤掉；开关也可能改了。没做的不记，以后还会补
            wanted = await self.wanted()
            let missing = log().missing(song.key, wanted: wanted, today: today)
            if missing.isEmpty { continue }
            guard mayStart(missing), let outcome = await prepare(song, missing), outcome != .needsNetwork else { return false }
            remember(song.key, wanted.filter { missing.contains($0.key) }, outcome == .failed)
        }
        return true
    }
}
