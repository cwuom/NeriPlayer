import Foundation
import NeriCore
import Observation

/// 用户偏好，改了立刻写进 UserDefaults
@Observable
final class AppSettings {
    private let store: UserDefaults

    var playback: PlaybackSettings { didSet { save(playback, Key.playback) } }
    var download: DownloadSettings { didSet { save(download, Key.download) } }
    var cacheLimitMegabytes: Int { didSet { store.set(cacheLimitMegabytes, forKey: Key.cacheLimit) } }
    var lyrics: LyricSettings { didSet { save(lyrics, Key.lyrics) } }
    var lyricCard: LyricCardStyle { didSet { save(lyricCard, Key.lyricCard) } }
    var look: LookSettings { didSet { save(look, Key.look) } }
    var home: HomeLayout { didSet { save(home, Key.home) } }
    var accent: AccentChoice { didSet { store.set(accent.rawValue, forKey: Key.accent) } }
    var appearance: AppearanceChoice { didSet { store.set(appearance.rawValue, forKey: Key.appearance) } }
    var sound: SoundSettings { didSet { save(sound, Key.sound) } }
    var vocals: VocalSettings { didSet { save(vocals, Key.vocals) } }
    /// 媒体库标签的先后，第一个是进来时打开的
    var librarySources: [LibrarySource] { didSet { store.set(librarySources.map(\.rawValue), forKey: Key.librarySources) } }
    var keepScreenOn: Bool { didSet { store.set(keepScreenOn, forKey: Key.keepScreenOn) } }
    var syncFavorites: Bool { didSet { store.set(syncFavorites, forKey: Key.syncFavorites) } }
    var insight: InsightSettings { didSet { save(insight, Key.insight) } }
    var remembersSearches: Bool { didSet { store.set(remembersSearches, forKey: Key.remembersSearches) } }
    /// 第一次打开时的引导看过了
    var hasOnboarded: Bool { didSet { store.set(hasOnboarded, forKey: Key.onboarded) } }
    var searchPlatform: Platform { didSet { store.set(searchPlatform.name, forKey: Key.searchPlatform) } }

    /// 0 是不留，-1 是不限制
    static let cacheChoices = [0, 256, 512, 1024, 2048, 5120, 10240, -1]
    var cacheLimitBytes: Int64 { cacheLimitMegabytes < 0 ? .max : Int64(cacheLimitMegabytes) << 20 }

    init(store: UserDefaults = .standard) {
        self.store = store
        store.register(defaults: [
            Key.cacheLimit: 1024,
            Key.keepScreenOn: true,
            Key.remembersSearches: true,
            Key.searchPlatform: Platform.netease.name
        ])
        playback = SettingsCoder.decode(store.data(forKey: Key.playback), fallback: PlaybackSettings())
        download = SettingsCoder.decode(store.data(forKey: Key.download), fallback: DownloadSettings())
        cacheLimitMegabytes = store.integer(forKey: Key.cacheLimit)
        lyrics = SettingsCoder.decode(store.data(forKey: Key.lyrics), fallback: LyricSettings())
        lyricCard = SettingsCoder.decode(store.data(forKey: Key.lyricCard), fallback: LyricCardStyle())
        look = SettingsCoder.decode(store.data(forKey: Key.look), fallback: LookSettings())
        home = SettingsCoder.decode(store.data(forKey: Key.home), fallback: HomeLayout())
        accent = store.string(forKey: Key.accent).flatMap(AccentChoice.init) ?? .neri
        appearance = store.string(forKey: Key.appearance).flatMap(AppearanceChoice.init) ?? .system
        sound = SettingsCoder.decode(store.data(forKey: Key.sound), fallback: SoundSettings())
        vocals = SettingsCoder.decode(store.data(forKey: Key.vocals), fallback: VocalSettings())
        let sources = (store.stringArray(forKey: Key.librarySources) ?? []).compactMap(LibrarySource.init)
        librarySources = sources + LibrarySource.allCases.filter { !sources.contains($0) }
        keepScreenOn = store.bool(forKey: Key.keepScreenOn)
        syncFavorites = store.bool(forKey: Key.syncFavorites)
        insight = SettingsCoder.decode(store.data(forKey: Key.insight), fallback: InsightSettings())
        remembersSearches = store.bool(forKey: Key.remembersSearches)
        hasOnboarded = store.bool(forKey: Key.onboarded)
        let saved = store.string(forKey: Key.searchPlatform)
        searchPlatform = Platform.entries.first { $0.name == saved } ?? .netease
    }

    private func save(_ value: some Encodable, _ key: String) { store.set(try? JSONEncoder().encode(value), forKey: key) }

    // MARK: 备份

    /// 改过的全部设置，能直接写成 JSON
    func archive() -> [String: Any] {
        Dictionary(uniqueKeysWithValues: Key.all.compactMap { key in
            guard let value = store.object(forKey: key) else { return nil }
            guard let data = value as? Data else { return (key, value) }
            return (try? JSONSerialization.jsonObject(with: data)).map { (key, $0) }
        })
    }

    /// 文件里没有的、认不出的都保持现在的样子
    func restore(_ values: [String: Any]) {
        func group<Value: Codable>(_ key: String, _ current: Value) -> Value {
            guard let saved = values[key] as? [String: Any] else { return current }
            return SettingsCoder.decode(try? JSONSerialization.data(withJSONObject: saved), fallback: current)
        }
        playback = group(Key.playback, playback)
        download = group(Key.download, download)
        lyrics = group(Key.lyrics, lyrics)
        lyricCard = group(Key.lyricCard, lyricCard)
        look = group(Key.look, look)
        home = group(Key.home, home)
        sound = group(Key.sound, sound)
        vocals = group(Key.vocals, vocals)
        insight = group(Key.insight, insight)
        if let limit = values[Key.cacheLimit] as? Int, Self.cacheChoices.contains(limit) { cacheLimitMegabytes = limit }
        accent = (values[Key.accent] as? String).flatMap(AccentChoice.init) ?? accent
        appearance = (values[Key.appearance] as? String).flatMap(AppearanceChoice.init) ?? appearance
        let sources = (values[Key.librarySources] as? [String] ?? []).compactMap(LibrarySource.init)
        if Set(sources).count == sources.count { librarySources = sources + librarySources.filter { !sources.contains($0) } }
        keepScreenOn = values[Key.keepScreenOn] as? Bool ?? keepScreenOn
        syncFavorites = values[Key.syncFavorites] as? Bool ?? syncFavorites
        remembersSearches = values[Key.remembersSearches] as? Bool ?? remembersSearches
    }

    private enum Key {
        static let playback = "playback"
        static let download = "download"
        static let cacheLimit = "cache.limit.mb"
        static let lyrics = "lyrics"
        static let lyricCard = "lyrics.card"
        static let look = "look"
        static let home = "home.layout"
        static let accent = "look.accent"
        static let appearance = "look.appearance"
        static let sound = "sound"
        static let vocals = "vocals"
        static let librarySources = "library.sources"
        static let keepScreenOn = "lyrics.keepScreenOn"
        static let syncFavorites = "favorites.sync.netease"
        static let insight = "insight"
        static let remembersSearches = "search.history"
        static let searchPlatform = "search.platform"
        static let onboarded = "onboarded"
        /// 写进备份文件的
        static let all = [
            playback, download, cacheLimit, lyrics, lyricCard, look, home, accent, appearance, sound, vocals, librarySources,
            keepScreenOn, syncFavorites, insight, remembersSearches
        ]
    }
}
