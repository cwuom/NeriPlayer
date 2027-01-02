import Foundation
import NeriCore

/// 下载相关的偏好，整份存成一个 JSON
struct DownloadSettings: Codable, Equatable {
    nonisolated static let parallelLimit = 8

    /// 和 Wi‑Fi 下的播放音质一样；关掉后各平台单独选
    var followsPlayback = true
    var quality = PlaybackSettings.Quality()
    var overCellular = false
    var parallel = 6
    /// 空着就用默认的写法
    var nameTemplate = ""
    var writesTags = true
    /// 新加进“我喜欢的音乐”的歌自己下载，只用 Wi‑Fi
    var autoFavorites = false

    /// 自己下载要占地方，剩得不多时先停下，手动点的下载不受影响
    nonisolated static let spareBytes: Int64 = 32_000_000_000

    nonisolated static var freeBytes: Int64 {
        (try? URL.documentsDirectory.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage ?? .max
    }

    static var hasSpareRoom: Bool { freeBytes >= spareBytes }
}
