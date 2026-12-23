import CryptoKit
import Foundation

/// 下载的歌把封面也留一份，断网时照样看得到
nonisolated enum OfflineCovers {
    private static let folder = URL.applicationSupportDirectory.appending(path: "download-covers", directoryHint: .isDirectory)

    /// 封面地址对应的本机图片，没留过时为空
    static func file(_ reference: String) -> URL? {
        let url = location(reference)
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    /// 返回图片内容，可以接着写进音频文件
    static func store(_ reference: String?) async -> Data? {
        guard let reference else { return nil }
        if let saved = file(reference) { return try? Data(contentsOf: saved) }
        guard let data = await ImagePipeline.shared.data(reference, pixels: 1080) else { return nil }
        if !FileManager.default.fileExists(atPath: folder.path) {
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            var url = folder, values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? url.setResourceValues(values)
        }
        try? data.write(to: location(reference), options: .atomic)
        return data
    }

    static func remove(_ reference: String) { try? FileManager.default.removeItem(at: location(reference)) }

    private static func location(_ reference: String) -> URL {
        folder.appending(path: SHA256.hash(data: Data(reference.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined() + ".jpg")
    }
}
