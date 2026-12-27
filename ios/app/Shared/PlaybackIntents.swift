import AppIntents

/// 小组件、控制中心和快捷指令能下的命令
nonisolated enum PlaybackCommand: String, AppEnum {
    case toggle, play, pause, next, previous, favorite, shuffleFavorites

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "播放操作"
    static let caseDisplayRepresentations: [PlaybackCommand: DisplayRepresentation] = [
        .toggle: "播放或暂停", .play: "继续播放", .pause: "暂停", .next: "下一首", .previous: "上一首", .favorite: "喜欢", .shuffleFavorites: "随机播放喜欢的音乐"
    ]
}

/// 命令都在应用进程里执行，应用启动时接上
enum PlaybackCenter {
    static var handler: (@MainActor (PlaybackCommand, _ song: String?) async -> Void)?

    static func run(_ command: PlaybackCommand, song: String? = nil) async { await handler?(command, song) }
}

/// 按下小组件上的按钮。系统会在后台拉起应用来执行，不会跳到应用里
struct PlaybackCommandIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "播放操作"
    static let isDiscoverable = false

    @Parameter(title: "操作") var command: PlaybackCommand
    /// 按下时上面显示的是哪首歌
    @Parameter(title: "歌曲") var song: String?

    init() {}
    init(_ command: PlaybackCommand, song: String? = nil) {
        self.command = command
        self.song = song
    }

    func perform() async throws -> some IntentResult {
        await PlaybackCenter.run(command, song: song)
        return .result()
    }
}

/// 控制中心的开关
struct SetPlayingIntent: SetValueIntent, AudioPlaybackIntent {
    static let title: LocalizedStringResource = "播放或暂停"
    static let isDiscoverable = false

    @Parameter(title: "正在播放") var value: Bool

    func perform() async throws -> some IntentResult {
        await PlaybackCenter.run(value ? .play : .pause)
        return .result()
    }
}
