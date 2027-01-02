import CryptoKit
import Foundation

/// 自动预处理看过哪些歌。没有它，每次都要重新取一遍几千首歌的歌词，才知道哪些已经算好。
/// 每一项都记着算它的版本，模型或算法换了以后会重做
nonisolated struct PrepareLog {
    struct Entry: Codable, Equatable {
        var items: [String: String]
        var day: Int
        var failed = false
        /// 空间摆法存在哪个文件里。以前的记录没有
        var placement: String?
    }

    private static let retryDays = 7
    private static let limit = 10_000

    let file: URL
    private(set) var entries: [String: Entry]
    /// 那个文件还在不在：存满时删最久没听的，损坏的也会删
    private let isStored: @Sendable (_ placement: String) -> Bool

    init(file: URL, isStored: @escaping @Sendable (_ placement: String) -> Bool = { _ in true }) {
        (self.file, self.isStored) = (file, isStored)
        entries = (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode([String: Entry].self, from: $0) } ?? [:]
    }

    static func today(_ date: Date = .now, _ calendar: Calendar = .current) -> Int {
        calendar.dateComponents([.day], from: Date(timeIntervalSinceReferenceDate: 0), to: date).day ?? 0
    }

    /// 还要做的几项。做不了的那些过几天再试，可能只是当时网络不好
    func missing(_ song: String, wanted: [PrepareItem: String], today: Int) -> Set<PrepareItem> {
        guard let entry = entries[Self.key(song)] else { return Set(wanted.keys) }
        if entry.failed, !(0..<Self.retryDays).contains(today - entry.day) { return Set(wanted.keys) }
        let isLost = entry.placement.map { !isStored($0) } ?? false
        return Set(wanted.filter { entry.items[$0.key.rawValue] != $0.value || isLost && $0.key == .spatial }.keys)
    }

    mutating func remember(_ song: String, items: [PrepareItem: String], placement: String? = nil, today: Int, failed: Bool) {
        let key = Self.key(song), before = entries[key].flatMap { $0.failed ? nil : $0 }
        let all = (before?.items ?? [:]).merging(items.map { ($0.key.rawValue, $0.value) }) { $1 }
        entries[key] = Entry(items: all, day: today, failed: failed, placement: items[.spatial] == nil ? before?.placement : placement)
        if entries.count > Self.limit, let oldest = entries.min(by: { $0.value.day < $1.value.day }) { entries[oldest.key] = nil }
        save()
    }

    /// 这一项的结果都不在了，下次重新做。别的几项还算数
    mutating func forget(_ item: PrepareItem) {
        guard entries.values.contains(where: { $0.items[item.rawValue] != nil }) else { return }
        for key in entries.keys { entries[key]?.items[item.rawValue] = nil }
        save()
    }

    private func save() {
        try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        // 存不下时只是下次再看一遍
        try? JSONEncoder().encode(entries).write(to: file, options: .atomic)
    }

    func handled(on day: Int) -> Int { entries.values.count { $0.day == day } }
    var prepared: Int { entries.values.count { !$0.failed } }

    /// 只要能认出是同一首，不必把歌的来源写在里面
    private static func key(_ song: String) -> String {
        SHA256.hash(data: Data(song.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
    }
}
