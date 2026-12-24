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
}
