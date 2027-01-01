import CryptoKit
import Foundation

/// 每首歌的空间摆法，不含任何声音，一首约 0.3 MB。空文件表示这首铺开以后比原来难听，一直放原曲
nonisolated struct SpatialStore: Sendable {
    enum Result: Equatable { case map(Data), keepsOriginal }

    /// 和核心里的版本号一起改，以前存的不再使用
    private static let revision = 1
    /// 大约 1,700 首四分钟的歌
    private static let limit: Int64 = 512 << 20

    static var version: String { String(revision) }

    var folder = URL.applicationSupportDirectory.appending(path: "spatial-maps", directoryHint: .isDirectory)
    var limit = Self.limit

    func read(_ songKey: String) -> Result? {
        let url = file(songKey)
        guard let data = try? Data(contentsOf: url) else { return nil }
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
        return data.isEmpty ? .keepsOriginal : .map(data)
    }

    func contains(_ songKey: String) -> Bool { FileManager.default.fileExists(atPath: file(songKey).path) }

    func write(_ songKey: String, _ result: Result) throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try folder.excludeFromBackup()
        let data = if case .map(let map) = result { map } else { Data() }
        try data.write(to: file(songKey), options: .atomic)
        trim()
    }

    /// 存在哪个文件里，没有结果时为空。自动预处理记着它，存满时删掉的、损坏的才会重做
    func name(_ songKey: String) -> String? { contains(songKey) ? file(songKey).lastPathComponent : nil }
    func holds(_ name: String) -> Bool { FileManager.default.fileExists(atPath: folder.appending(path: name).path) }

    /// 损坏的拿掉，下次可以重新算
    func forget(_ songKey: String) { try? FileManager.default.removeItem(at: file(songKey)) }

    /// 快满时自动预处理不再往里加，免得把更可能听到的挤掉
    var hasRoom: Bool { usedBytes < limit / 10 * 9 }
    var usedBytes: Int64 { files().reduce(0) { $0 + $1.size } }

    func file(_ songKey: String) -> URL {
        folder.appending(path: SHA256.hash(data: Data("\(songKey)\0\(Self.revision)".utf8)).prefix(20).map { String(format: "%02x", $0) }.joined() + ".map")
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
        return ((try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: Array(keys))) ?? []).map { url in
            let values = try? url.resourceValues(forKeys: keys)
            return (url, Int64(values?.fileSize ?? 0), values?.contentModificationDate ?? .distantPast)
        }
    }
}
