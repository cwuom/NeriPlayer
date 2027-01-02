import Foundation

/// 能提前替歌曲做好的事
nonisolated enum PrepareItem: String, Codable, CaseIterable, Identifiable, Sendable {
    /// 情绪和高潮
    case mood
    case lyrics
    case spatial

    var id: Self { self }
}

/// 预处理的偏好，和安卓的几项一样
nonisolated struct PrepareSettings: Codable, Equatable, Sendable {
    /// 戴着支持的耳机时用空间音频放，只对预处理过的歌有效
    var spreadsSound = false
    /// 充电并且连着 Wi-Fi 时自动预处理我喜欢的和最近听的
    var isAutomatic = false
    /// 上次手动预处理选了哪些
    var chosen = PrepareItem.allCases
}
