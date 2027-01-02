import CryptoKit
import Foundation

/// 每首歌的空间摆法，不含任何声音，一首约 0.2 MB。文件名里写着是哪一版算法算的
nonisolated struct SpatialStore: Sendable {
    /// 和核心里的版本号一起改，以前存的不再使用，启动时删掉
    private static let revision = 6
    /// 大约 2,700 首四分钟的歌
    private static let limit: Int64 = 512 << 20

    static var version: String { String(revision) }

    var folder = URL.applicationSupportDirectory.appending(path: "spatial-maps", directoryHint: .isDirectory)
    var limit = Self.limit
    var revision = Self.revision

    func read(_ songKey: String) -> Data? {
        let url = file(songKey)
        guard let data = try? Data(contentsOf: url), !data.isEmpty else { return nil }
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
        return data
    }

    func contains(_ songKey: String) -> Bool { holds(file(songKey).lastPathComponent) }

    func write(_ songKey: String, _ map: Data) throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try folder.excludeFromBackup()
        try map.write(to: file(songKey), options: .atomic)
        trim()
    }

    /// 存在哪个文件里，没有结果时为空。自动预处理记着它，存满时删掉的、损坏的才会重做
    func name(_ songKey: String) -> String? { contains(songKey) ? file(songKey).lastPathComponent : nil }
    /// 空的是写到一半断掉的，当成没有，下次重新算
    func holds(_ name: String) -> Bool { ((try? folder.appending(path: name).resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0) > 0 }

    /// 损坏的拿掉，下次可以重新算
    func forget(_ songKey: String) { try? FileManager.default.removeItem(at: file(songKey)) }

    /// 快满时自动预处理不再往里加，免得把更可能听到的挤掉
    var hasRoom: Bool { usedBytes < limit / 10 * 9 }
    var usedBytes: Int64 { files().reduce(0) { $0 + $1.size } }

    func file(_ songKey: String) -> URL {
        folder.appending(path: SHA256.hash(data: Data(songKey.utf8)).prefix(20).map { String(format: "%02x", $0) }.joined() + suffix)
    }

    private var suffix: String { ".\(revision).map" }

    /// 别的版本算的用不上了，启动时在后台删掉，以后重新算
    func dropOutdated() {
        for file in files() where !file.url.lastPathComponent.hasSuffix(suffix) { try? FileManager.default.removeItem(at: file.url) }
    }

    private func trim() {
        let files = files()
        var total = files.reduce(0) { $0 + $1.size }
        guard total > limit else { return }
        // 一次多删一点，不用每首都整理一遍。先删最久没听的
        for file in files.sorted(by: { $0.usedAt < $1.usedAt }) where total > limit / 10 * 9 {
            try? FileManager.default.removeItem(at: file.url)
            total -= file.size
        }
    }

    private func files() -> [(url: URL, size: Int64, usedAt: Date)] {
        let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey]
        return ((try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: Array(keys))) ?? []).filter { $0.pathExtension == "map" }.map { url in
            let values = try? url.resourceValues(forKeys: keys)
            return (url, Int64(values?.fileSize ?? 0), values?.contentModificationDate ?? .distantPast)
        }
    }
}
