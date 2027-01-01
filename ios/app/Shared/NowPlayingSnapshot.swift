import Foundation

/// 应用写、小组件读的一份“正在播放”。放在两边都能读的地方，不走网络
nonisolated struct NowPlayingSnapshot: Codable, Equatable, Sendable {
    struct Line: Codable, Equatable, Sendable {
        /// 从歌曲开头算的秒数
        var start: Double
        var text: String
        var translation: String?
    }

    struct Upcoming: Codable, Equatable, Sendable {
        var title: String
        var artist: String
    }

    var key: String
    var title: String
    var artist: String
    /// 按下了播放。加载和卡住的时候也算
    var isPlaying: Bool
    /// 声音真的在走
    var isMoving: Bool
    var isFavorite: Bool
    /// 房间里别人设备上的歌收藏不了，不画红心。上个版本写的没有这一项，照常画
    var canFavorite: Bool?
    /// 在 `at` 这一刻放到了第几秒，之后的进度由小组件自己推算
    var position: Double
    var duration: Double
    var rate: Double
    var at: Date
    /// 封面文件已经是这首歌的
    var hasCover: Bool
    var next: [Upcoming] = []
    /// 空表示应用还没送来，空列表表示这首歌没有能跟着走的歌词
    var lines: [Line]?

    static let widgetKind = "now-playing"
    static let lyricWidgetKind = "lyrics"
    static let controlKind = "playback"
    /// 刚放上桌面的歌词小组件用它叫应用送歌词来
    static let needsLyrics = "moe.ouom.neriplayer.needs-lyrics"

    static func load() -> NowPlayingSnapshot? { SharedFiles.read(.song).flatMap { try? JSONDecoder().decode(NowPlayingSnapshot.self, from: $0) } }

    /// 没有在放的歌时传空，小组件会回到空白的样子。返回写成了没有
    static func save(_ snapshot: NowPlayingSnapshot?) -> Bool { SharedFiles.write(snapshot.flatMap { try? JSONEncoder().encode($0) }, to: .song) }

    var clock: SongClock { SongClock(position: position, duration: duration, rate: rate, at: at, isMoving: isMoving) }

    func date(of second: Double) -> Date { at.addingTimeInterval((second - position) / max(rate, 0.1)) }
}
