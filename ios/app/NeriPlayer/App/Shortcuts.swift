import AppIntents

/// 对 Siri 说一句，或者放进快捷指令里自动执行
nonisolated struct ResumeMusicIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "继续播放"
    static let description = IntentDescription("接着放上次的歌。还没有放过时，随机播放喜欢的音乐。")

    func perform() async throws -> some IntentResult {
        await AppModel.shared.run(.play)
        return .result()
    }
}

nonisolated struct ShuffleFavoritesIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "随机播放喜欢的音乐"

    func perform() async throws -> some IntentResult {
        await AppModel.shared.run(.shuffleFavorites)
        return .result()
    }
}

nonisolated struct NextSongIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "下一首"

    func perform() async throws -> some IntentResult {
        await AppModel.shared.run(.next)
        return .result()
    }
}

nonisolated struct LikeSongIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "喜欢这首歌"
    static let description = IntentDescription("把正在播放的歌加进或移出“我喜欢的音乐”。")

    func perform() async throws -> some IntentResult {
        await AppModel.shared.run(.favorite)
        return .result()
    }
}

nonisolated struct NeriShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: ResumeMusicIntent(), phrases: ["用\(.applicationName)继续播放", "打开\(.applicationName)放歌"], shortTitle: "继续播放", systemImageName: "play.fill")
        AppShortcut(intent: ShuffleFavoritesIntent(), phrases: ["用\(.applicationName)播放喜欢的音乐"], shortTitle: "随机播放喜欢的音乐", systemImageName: "heart.fill")
        AppShortcut(intent: LikeSongIntent(), phrases: ["在\(.applicationName)里喜欢这首歌"], shortTitle: "喜欢这首歌", systemImageName: "heart")
    }
}
