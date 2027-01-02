import Foundation

/// 量一件事花了多久，等别人的时间不算
@MainActor
final class Stopwatch {
    private let began = ContinuousClock.now
    private var waited = Duration.zero

    var elapsed: Duration { began.duration(to: .now) - waited }

    func waiting<Value>(for work: () async throws -> Value) async rethrows -> Value {
        let start = ContinuousClock.now
        defer { waited += start.duration(to: .now) }
        return try await work()
    }
}

/// 预处理一首歌各花了多久。几项同时做，加起来会比总共的长
nonisolated struct PrepareTimes: Equatable, Sendable {
    var total = Duration.zero
    /// 本机有的歌不用下载
    var download: Duration?
    /// 以前算过、不用再算的不在里面
    var items: [PrepareItem: Duration] = [:]
}
