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
    /// 点网易云歌曲的红心时，收藏到哪里
    var favoriteTarget: SyncFavoriteTarget { didSet { store.set(favoriteTarget.name, forKey: Key.favoriteTarget) } }
    /// 听完歌以后隔多久才同步一次听歌记录，0 是每次都同步
    var historySyncMinutes: Int { didSet { store.set(historySyncMinutes, forKey: Key.historySyncMinutes) } }
    static let historySyncChoices = [0, 10, 15, 30]
    /// 用流量时不自己去同步，自己点的不管
    var syncsOnWifiOnly: Bool { didSet { store.set(syncsOnWifiOnly, forKey: Key.syncsOnWifiOnly) } }
    /// 收藏网易云歌单时，账号里也收藏
    var syncsNeteasePlaylists: Bool { didSet { store.set(syncsNeteasePlaylists, forKey: Key.syncsNeteasePlaylists) } }
    /// 喜欢的歌和音乐服务器上的星标互相同步。会改动服务器，换设备以后要重新打开，所以不写进备份
    var syncsServerLikes: Bool { didSet { store.set(syncsServerLikes, forKey: Key.syncsServerLikes) } }
    var content: ContentSettings { didSet { save(content, Key.content) } }
    var network: NetworkSettings { didSet { save(network, Key.network) } }
    var dataServer: DataServerSettings { didSet { save(dataServer, Key.dataServer) } }
    var insight: InsightSettings { didSet { save(insight, Key.insight) } }
    var preparing: PrepareSettings { didSet { save(preparing, Key.preparing) } }
    var remembersSearches: Bool { didSet { store.set(remembersSearches, forKey: Key.remembersSearches) } }
    /// 第一次打开时的引导看过了
    var hasOnboarded: Bool { didSet { store.set(hasOnboarded, forKey: Key.onboarded) } }
    /// 同意的是哪一版使用说明，0 是还没同意过
    var acceptedStatement: Int { didSet { store.set(acceptedStatement, forKey: Key.acceptedStatement) } }
    var hasConsented: Bool { acceptedStatement >= Statement.version }
    /// 没选过时跟着地区走
    var searchPlatform: Platform {
        get { chosenSearchPlatform ?? content.streamingPlatforms[0] }
        set {
            chosenSearchPlatform = newValue
            store.set(newValue.name, forKey: Key.searchPlatform)
        }
    }
    private var chosenSearchPlatform: Platform?

    /// 0 是不留，-1 是不限制
    static let cacheChoices = [0, 256, 512, 1024, 2048, 5120, 10240, -1]
    var cacheLimitBytes: Int64 { cacheLimitMegabytes < 0 ? .max : Int64(cacheLimitMegabytes) << 20 }

    init(store: UserDefaults = .standard) {
        self.store = store
        store.register(defaults: [
            Key.cacheLimit: 1024,
            Key.historySyncMinutes: 10,
            Key.keepScreenOn: true,
            Key.remembersSearches: true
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
        favoriteTarget = .named(store.string(forKey: Key.favoriteTarget))
        syncsNeteasePlaylists = store.bool(forKey: Key.syncsNeteasePlaylists)
        historySyncMinutes = store.integer(forKey: Key.historySyncMinutes)
        syncsOnWifiOnly = store.bool(forKey: Key.syncsOnWifiOnly)
        syncsServerLikes = store.bool(forKey: Key.syncsServerLikes)
        let content = SettingsCoder.decode(store.data(forKey: Key.content), fallback: ContentSettings())
        self.content = content
        network = SettingsCoder.decode(store.data(forKey: Key.network), fallback: NetworkSettings())
        dataServer = SettingsCoder.decode(store.data(forKey: Key.dataServer), fallback: DataServerSettings())
        insight = SettingsCoder.decode(store.data(forKey: Key.insight), fallback: InsightSettings())
        preparing = SettingsCoder.decode(store.data(forKey: Key.preparing), fallback: PrepareSettings())
        remembersSearches = store.bool(forKey: Key.remembersSearches)
        hasOnboarded = store.bool(forKey: Key.onboarded)
        acceptedStatement = store.integer(forKey: Key.acceptedStatement)
        let saved = store.string(forKey: Key.searchPlatform)
        chosenSearchPlatform = Platform.entries.first { $0.name == saved }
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
        preparing = group(Key.preparing, preparing)
        if let limit = values[Key.cacheLimit] as? Int, Self.cacheChoices.contains(limit) { cacheLimitMegabytes = limit }
        accent = (values[Key.accent] as? String).flatMap(AccentChoice.init) ?? accent
        appearance = (values[Key.appearance] as? String).flatMap(AppearanceChoice.init) ?? appearance
        let sources = (values[Key.librarySources] as? [String] ?? []).compactMap(LibrarySource.init)
        if Set(sources).count == sources.count { librarySources = sources + librarySources.filter { !sources.contains($0) } }
        keepScreenOn = values[Key.keepScreenOn] as? Bool ?? keepScreenOn
        if let target = values[Key.favoriteTarget] as? String { favoriteTarget = .named(target) }
        syncsNeteasePlaylists = values[Key.syncsNeteasePlaylists] as? Bool ?? syncsNeteasePlaylists
        if let minutes = values[Key.historySyncMinutes] as? Int, Self.historySyncChoices.contains(minutes) { historySyncMinutes = minutes }
        syncsOnWifiOnly = values[Key.syncsOnWifiOnly] as? Bool ?? syncsOnWifiOnly
        content = group(Key.content, content)
        network = group(Key.network, network)
        dataServer = group(Key.dataServer, dataServer)
        remembersSearches = values[Key.remembersSearches] as? Bool ?? remembersSearches
    }

    /// 全部恢复成刚装好的样子。账号、歌单和下载都不动，也不用重新走一遍引导
    func reset() {
        let name = "settings.defaults"
        let empty = UserDefaults(suiteName: name)!
        empty.removePersistentDomain(forName: name)
        Key.all.forEach { store.removeObject(forKey: $0) }
        take(from: AppSettings(store: empty))
        syncsServerLikes = false
        chosenSearchPlatform = nil
        store.removeObject(forKey: Key.searchPlatform)
    }

    /// 现在这样留一份，导入以后不满意可以原样换回来
    func copy() -> AppSettings {
        let name = "settings.copy"
        let empty = UserDefaults(suiteName: name)!
        empty.removePersistentDomain(forName: name)
        let copy = AppSettings(store: empty)
        copy.take(from: self)
        return copy
    }

    /// 写进备份文件的那些全部照 `other` 来
    func take(from other: AppSettings) {
        playback = other.playback
        download = other.download
        cacheLimitMegabytes = other.cacheLimitMegabytes
        lyrics = other.lyrics
        lyricCard = other.lyricCard
        look = other.look
        home = other.home
        accent = other.accent
        appearance = other.appearance
        sound = other.sound
        vocals = other.vocals
        librarySources = other.librarySources
        keepScreenOn = other.keepScreenOn
        favoriteTarget = other.favoriteTarget
        syncsNeteasePlaylists = other.syncsNeteasePlaylists
        historySyncMinutes = other.historySyncMinutes
        syncsOnWifiOnly = other.syncsOnWifiOnly
        content = other.content
        network = other.network
        dataServer = other.dataServer
        insight = other.insight
        preparing = other.preparing
        remembersSearches = other.remembersSearches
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
        static let favoriteTarget = "favorites.target"
        static let syncsNeteasePlaylists = "playlists.sync.netease"
        static let historySyncMinutes = "sync.history.minutes"
        static let syncsOnWifiOnly = "sync.wifi.only"
        static let syncsServerLikes = "favorites.sync.servers"
        static let content = "content"
        static let network = "network"
        static let dataServer = "data.server"
        static let insight = "insight"
        static let preparing = "preparing"
        static let remembersSearches = "search.history"
        static let searchPlatform = "search.platform"
        static let onboarded = "onboarded"
        static let acceptedStatement = "statement.accepted"
        /// 写进备份文件的
        static let all = [
            playback, download, cacheLimit, lyrics, lyricCard, look, home, accent, appearance, sound, vocals, librarySources,
            keepScreenOn, favoriteTarget, syncsNeteasePlaylists, historySyncMinutes, syncsOnWifiOnly, content, network, dataServer, insight, preparing, remembersSearches
        ]
    }
}

extension SyncFavoriteTarget {
    static func named(_ name: String?) -> SyncFavoriteTarget { entries.first { $0.name == name } ?? .local }
}
