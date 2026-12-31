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
        /// 后来加的几项。更新应用时上个版本开着的那张没有它们，读不出来就收不掉，所以可以为空
        /// 收藏不了的歌也空着，红心就不画
        var song: String?
        var isFavorite: Bool?
        var clock: SongClock?
    }
}
