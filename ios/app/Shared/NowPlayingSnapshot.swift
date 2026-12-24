import Foundation

/// 应用写、小组件读的一份“正在播放”。放在两边共用的文件夹里，不走网络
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

    static let group = "group.moe.ouom.neriplayer"
    static let widgetKind = "now-playing"
    static let lyricWidgetKind = "lyrics"
    static let controlKind = "playback"
    /// 刚放上桌面的歌词小组件用它叫应用送歌词来
    static let needsLyrics = "moe.ouom.neriplayer.needs-lyrics"

    /// AltStore 这类工具签名时会给共用文件夹改名，新名字写在 ALTAppGroups 里。
    /// 有的签名没有这项权限，这时小组件只当快捷入口用
    private static let folder: URL? = {
        let renamed = Bundle.main.object(forInfoDictionaryKey: "ALTAppGroups") as? [String] ?? []
        return ([group] + renamed).lazy.compactMap { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) }.first
    }()
    static var cover: URL? { folder?.appending(path: "cover.jpg") }
    /// 灵动岛用的，图片大过它显示的尺寸系统会画成灰块
    static var smallCover: URL? { folder?.appending(path: "cover-small.jpg") }
    static var backdrop: URL? { folder?.appending(path: "backdrop.png") }
    private static var file: URL? { folder?.appending(path: "now-playing.json") }

    static func load() -> NowPlayingSnapshot? {
        file.flatMap { try? Data(contentsOf: $0) }.flatMap { try? JSONDecoder().decode(NowPlayingSnapshot.self, from: $0) }
    }

    /// 没有在放的歌时传空，小组件会回到空白的样子
    static func save(_ snapshot: NowPlayingSnapshot?) {
        guard let file else { return }
        guard let snapshot, let data = try? JSONEncoder().encode(snapshot) else {
            try? FileManager.default.removeItem(at: file)
            return
        }
        try? data.write(to: file, options: .atomic)
    }

    /// 这首歌从头放到尾对应的时间段。暂停时没有
    var interval: ClosedRange<Date>? {
        guard isMoving, duration > 0, rate > 0 else { return nil }
        let start = at.addingTimeInterval(-position / rate)
        return start...start.addingTimeInterval(duration / rate)
    }

    func date(of second: Double) -> Date { at.addingTimeInterval((second - position) / max(rate, 0.1)) }
}
