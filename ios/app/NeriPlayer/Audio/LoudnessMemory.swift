import Foundation

/// 每首歌量到过的响度。再放时直接从合适的音量开始，不用重新听一遍才稳定。
/// 放在缓存目录里，丢了只是重新量
final class LoudnessMemory {
    private struct Entry: Codable {
        var rms: Float
        var peak: Float
        var seconds: Float
    }

    private static let limit = 2000
    private var entries: [String: Entry] = [:]
    /// 最近用过的在后面
    private var order: [String] = []
    private var saving: Task<Void, Never>?
    private let file: URL

    init(directory: URL = .cachesDirectory) {
        file = directory.appending(path: "loudness.json")
        guard let data = try? Data(contentsOf: file), let saved = try? JSONDecoder().decode([String: Entry].self, from: data) else { return }
        entries = saved
        order = Array(saved.keys)
    }

    subscript(key: String) -> NeriLoudness {
        guard let entry = entries[key] else { return NeriLoudness() }
        return NeriLoudness(rms: entry.rms, peak: entry.peak, seconds: entry.seconds)
    }

    /// 只听了个开头的不算数，也不盖掉更完整的旧结果
    func record(_ key: String, _ loudness: NeriLoudness) {
        guard loudness.seconds >= 20, loudness.rms > 0, loudness.rms.isFinite, loudness.peak.isFinite else { return }
        if let old = entries[key], loudness.seconds < old.seconds * 0.8, loudness.seconds < 120 { return }
        entries[key] = Entry(rms: loudness.rms, peak: loudness.peak, seconds: loudness.seconds)
        order.removeAll { $0 == key }
        order.append(key)
        while order.count > Self.limit { entries[order.removeFirst()] = nil }
        save()
    }

    private func save() {
        guard saving == nil else { return }
        saving = Task {
            try? await Task.sleep(for: .seconds(5))
            saving = nil
            let data = try? JSONEncoder().encode(entries), file = file
            Task.detached(priority: .utility) { try? data?.write(to: file, options: .atomic) }
        }
    }
}
