import ActivityKit

/// 锁屏和灵动岛上的歌词
nonisolated struct LyricActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var title: String
        var artist: String
        /// 正在唱的一句，间奏时为空
        var line: String?
        var translation: String?
        var next: String?
        var isPlaying: Bool
        /// 封面文件变了就换一个数，让系统重画
        var cover: Int
    }
}
