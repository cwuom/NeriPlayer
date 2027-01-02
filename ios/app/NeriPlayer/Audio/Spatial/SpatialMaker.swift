import Foundation

/// 算摆法都从这里过：正在放的、预处理的排着队，一次只算一首，同一首不会算两遍
@MainActor
final class SpatialMaker {
    typealias Analyze = @Sendable (_ source: SongSource, _ seconds: Double, _ network: URL) async throws -> Data

    let store: SpatialStore
    private let analyze: Analyze
    private let turns = Wakeup()
    /// 正在算的那首
    private var working: String?
    /// 正在放的有几首在等，预处理的让它先来
    private var urgent = 0

    init(store: SpatialStore, analyze: @escaping Analyze = { try await SpatialAnalyst.analyze($0, seconds: $1, network: $2) }) {
        (self.store, self.analyze) = (store, analyze)
    }

    /// 存着的有没有用。坏了的拿掉，以后重新算
    @concurrent static func facts(_ recording: String, in store: SpatialStore) async -> SpatialFacts? {
        guard let map = store.read(recording) else { return nil }
        if let facts = SpatialFacts(map) { return facts }
        store.forget(recording)
        return nil
    }

    /// 算好存下来。排队的时候别人已经算过这首的话直接用它的
    func make(_ recording: String, from source: SongSource, seconds: Double, network: SpatialNetwork, isUrgent: Bool) async throws -> SpatialFacts {
        try await takeTurn(recording, isUrgent: isUrgent)
        defer {
            working = nil
            turns.ring()
        }
        if let known = await Self.facts(recording, in: store), known.fits(seconds) { return known }
        let map = try await analyze(source, seconds, network.file)
        guard let facts = SpatialFacts(map) else { throw SpatialAnalyst.Trouble.unavailable }
        try store.write(recording, map)
        return facts
    }

    /// 正在算这首的话，等它算完
    func settle(_ recording: String) async throws { try await turns.until { working != recording } }

    private func takeTurn(_ recording: String, isUrgent: Bool) async throws {
        if isUrgent { urgent += 1 }
        defer {
            if isUrgent {
                urgent -= 1
                // 中途不等了的，可能正拦着预处理的
                turns.ring()
            }
        }
        // 看到空着马上就占下，中间不能再等
        while working != nil || !isUrgent && urgent > 0 { try await turns.next() }
        working = recording
    }
}
