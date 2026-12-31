import Foundation

/// 记下每天用了多少流量，分用途和网络，只存在这台设备上
nonisolated final class TrafficMeter: @unchecked Sendable {
    static let shared = TrafficMeter()

    enum Purpose: String, CaseIterable, Codable, Sendable { case playback, download, cover, content, sync, mods, rooms }

    struct Day: Codable, Equatable, Sendable, Identifiable {
        /// 当地时间的 2026-12-23
        var id: String
        var wifi: [String: Int64] = [:]
        var cellular: [String: Int64] = [:]
        /// 从缓存里读、没有重新下载的
        var saved: Int64 = 0

        func bytes(_ purpose: Purpose) -> Int64 { (wifi[purpose.rawValue] ?? 0) + (cellular[purpose.rawValue] ?? 0) }
        var wifiBytes: Int64 { wifi.values.reduce(0, +) }
        var cellularBytes: Int64 { cellular.values.reduce(0, +) }
    }

    private static let keptDays = 400
    private let lock = NSLock()
    private let file: URL
    private var days: [Day]
    private var isDirty = false
    private var onCellular = false

    init(file: URL = URL.applicationSupportDirectory.appending(path: "traffic.json")) {
        self.file = file
        days = (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode([Day].self, from: $0) } ?? []
    }

    var isOnCellular: Bool {
        get { lock.withLock { onCellular } }
        set { lock.withLock { onCellular = newValue } }
    }

    func add(_ bytes: Int64, _ purpose: Purpose) {
        guard bytes > 0 else { return }
        change { day, cellular in
            if cellular { day.cellular[purpose.rawValue, default: 0] += bytes } else { day.wifi[purpose.rawValue, default: 0] += bytes }
        }
    }

    func addSaved(_ bytes: Int64) {
        guard bytes > 0 else { return }
        change { day, _ in day.saved += bytes }
    }

    /// 从早到晚
    func snapshot() -> [Day] { lock.withLock { days } }

    /// 进后台时写一次就够，丢几分钟的数没有关系
    func save() {
        let content: [Day]? = lock.withLock {
            guard isDirty else { return nil }
            isDirty = false
            return days
        }
        guard let content, let data = try? JSONEncoder().encode(content) else { return }
        try? data.write(to: file, options: .atomic)
    }

    func clear() {
        lock.withLock {
            days = []
            isDirty = true
        }
        save()
    }

    static func name(of date: Date) -> String {
        let parts = Calendar.current.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    private func change(_ body: (inout Day, Bool) -> Void) {
        lock.withLock {
            let today = Self.name(of: .now)
            if days.last?.id != today {
                // 时钟往回调过的话，那天可能已经在前面了
                if let index = days.firstIndex(where: { $0.id == today }) { days.append(days.remove(at: index)) } else { days.append(Day(id: today)) }
                if days.count > Self.keptDays { days.removeFirst(days.count - Self.keptDays) }
            }
            body(&days[days.count - 1], onCellular)
            isDirty = true
        }
    }
}
