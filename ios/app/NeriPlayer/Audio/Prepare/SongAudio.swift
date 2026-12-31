import AVFoundation
import NeriCore

/// 预处理要听的一份声音：本机有就用本机的，没有就取一份最低音质，用完即删
@MainActor
final class SongAudio {
    enum Trouble: Error { case metered, unreachable }

    /// 网络不好时最多等这么久没有动静
    private static let patience = Duration.seconds(60)

    let song: Song
    private let core: MusicCore
    private let cache: StreamCache
    private let network: StreamNetwork
    private let downloads: DownloadManager
    private let canDownload: () -> Bool
    private var found: (source: SongSource, seconds: Double)?
    private var hold: StreamCache.Hold?
    private var fetched: String?

    init(song: Song, core: MusicCore, cache: StreamCache, network: StreamNetwork, downloads: DownloadManager, canDownload: @escaping () -> Bool) {
        (self.song, self.core, self.cache, self.network) = (song, core, cache, network)
        (self.downloads, self.canDownload) = (downloads, canDownload)
    }

    /// 播放时用来找结果的名字
    func recording() async -> String? {
        if song.isRemote { return song.key }
        guard let file = await downloads.file(of: song) else { return nil }
        return Recording.name(of: song, at: file)
    }

    /// 几项共用同一份，第一次要用时才取
    func get() async throws -> (source: SongSource, seconds: Double) {
        if let found { return found }
        let source: SongSource = if let file = await downloads.file(of: song) { .file(file) } else { try await fetch() }
        guard case .file(let url, _) = source else { throw CocoaError(.fileReadUnknown) }
        let duration = try await AVURLAsset(url: url, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true]).load(.duration)
        guard duration.isNumeric, duration.seconds > 1 else { throw CocoaError(.fileReadCorruptFile) }
        found = (source, duration.seconds)
        return (source, duration.seconds)
    }

    func close() {
        (found, hold) = (nil, nil)
        // 播放时要的是用户选的音质，这份留着只占地方
        if let fetched { cache.drop(key: fetched) }
        fetched = nil
    }

    private func fetch() async throws -> SongSource {
        guard canDownload() else { throw Trouble.metered }
        let stream = try await core.resolveForDownload(song: song, quality: .low)
        guard Recording.name(of: song, playing: stream) != nil, let url = URL(string: stream.url) else { throw Trouble.unreachable }
        if let kept = cache.hold(key: stream.cacheKey) { return keep(kept) }
        let loader = StreamLoader(source: StreamSource(stream, url: url), cache: cache, network: network)
        _ = try await loader.open()
        fetched = stream.cacheKey
        var last = (bytes: Int64(0), at: ContinuousClock.now)
        while true {
            if let done = cache.hold(key: stream.cacheKey) { return keep(done) }
            guard canDownload() else { throw Trouble.metered }
            loader.askAgain()
            let bytes = loader.readyBytes
            if bytes != last.bytes { last = (bytes, .now) }
            guard last.at.duration(to: .now) < Self.patience else { throw Trouble.unreachable }
            try await Task.sleep(for: .milliseconds(150))
        }
    }

    private func keep(_ hold: StreamCache.Hold) -> SongSource {
        self.hold = hold
        return .file(hold.url, key: hold.key)
    }
}
