import Foundation

/// 在 `at` 这一刻放到了第几秒，之后的进度由小组件和灵动岛自己推算
nonisolated struct SongClock: Codable, Hashable, Sendable {
    var position: Double
    var duration: Double
    var rate: Double
    var at: Date
    /// 声音真的在走
    var isMoving: Bool

    /// 这首歌从头放到尾对应的时间段。暂停时没有
    var interval: ClosedRange<Date>? {
        guard isMoving, duration > 0, rate > 0 else { return nil }
        let start = at.addingTimeInterval(-position / rate)
        return start...start.addingTimeInterval(duration / rate)
    }

    func position(at date: Date) -> Double { isMoving ? position + date.timeIntervalSince(at) * rate : position }

    /// 按这份推算出来的和 `next` 对得上，不用换。拖过进度或者卡过以后就对不上了
    func agrees(with next: SongClock) -> Bool {
        isMoving == next.isMoving && rate == next.rate && abs(duration - next.duration) < 0.5 && abs(position(at: next.at) - next.position) <= 1.5
    }
}
