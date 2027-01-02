import AVFoundation
import NeriCore

/// 预处理要听的一份声音：本机有就用本机的，没有就取一份最低音质。几处可以一起用，最后一处用完就删
@MainActor
final class SongAudio {
    enum Trouble: Error { case metered, unreachable }

    /// 网络不好时最多等这么久没有动静
    private static let patience = Duration.seconds(60)

    let song: Song
    private let core: MusicCore
    private let cache: StreamCache
    private let network: StreamNetwork
    private let downloaded: () async -> URL?
    private let canDownload: () -> Bool
    private let wifi: () -> Int?
    private var local: Task<URL?, Never>?
    private var hold: StreamCache.Hold?
    private var fetched: String?
    private var getting: Task<Void, Never>?
    private var found: Result<(source: SongSource, seconds: Double), any Error>?
    private let arrival = Wakeup()
    /// 有几处在用
    private var users = 1
    private var isClosed: Bool { users <= 0 }
    /// 下载花了多久，本机有的歌是空的
    private(set) var downloadTime: Duration?

    init(song: Song, core: MusicCore, cache: StreamCache, network: StreamNetwork, downloaded: @escaping () async -> URL?, canDownload: @escaping () -> Bool, wifi: @escaping () -> Int?) {
        (self.song, self.core, self.cache, self.network) = (song, core, cache, network)
        (self.downloaded, self.canDownload, self.wifi) = (downloaded, canDownload, wifi)
    }

    /// 播放时用来找结果的名字。下载好的先认文件：换过来源的那一份，不能记在这首歌自己的录音名下
    func recording() async -> String? {
        if let file = await file() { return RecordingID.name(of: song, at: file) }
        return song.isRemote ? song.key : nil
    }

    /// 只问一次。名字定了以后才下载好的可能是另一份录音，这次不用它
    private func file() async -> URL? {
        let task = local ?? Task { [downloaded] in await downloaded() }
        local = task
        return await task.value
    }

    /// 又有一处要听同一首，用完也要 `close`。已经收掉的用不了
    func join() -> Bool {
        guard !isClosed else { return false }
        users += 1
        return true
    }

    /// 第一次要用时才取。同时来要也只取一次，取不到时一起知道。谁不等了马上就走，不耽误别处
    func get() async throws -> (source: SongSource, seconds: Double) {
        // 提前下载的那首还在查要不要声音时，用户可能已经不做了
        guard !isClosed else { throw CancellationError() }
        getting = getting ?? Task {
            do { found = .success(try await find()) } catch { found = .failure(error) }
            arrival.ring()
        }
        while true {
            if let found { return try found.get() }
            try await arrival.next()
        }
    }

    private func find() async throws -> (source: SongSource, seconds: Double) {
        let source: SongSource = if let file = await file() { .file(file) } else { try await fetch() }
        guard case .file(let url, _) = source else { throw CocoaError(.fileReadUnknown) }
        return (source, try await Self.measure(url))
    }

    /// 整首到底有多长，秒
    static func measure(_ file: URL) async throws -> Double {
        let duration = try await AVURLAsset(url: file, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true]).load(.duration)
        guard duration.isNumeric, duration.seconds > 1 else { throw CocoaError(.fileReadCorruptFile) }
        return duration.seconds
    }

    func close() {
        users -= 1
        guard isClosed else { return }
        getting?.cancel()
        (getting, found, hold) = (nil, nil, nil)
        // 播放时要的是用户选的音质，这份留着只占地方
        if let fetched { cache.drop(key: fetched) }
        fetched = nil
    }

    private func fetch() async throws -> SongSource {
        guard canDownload() else { throw Trouble.metered }
        let stream = try await Self.reading(over: wifi) { [core, song] in try await core.resolveForDownload(song: song, quality: .low) }
        guard RecordingID.name(of: song, playing: stream) == song.key, let url = URL(string: stream.url) else { throw Trouble.unreachable }
        if let kept = cache.hold(key: stream.cacheKey) { return keep(kept) }
        // 查地址的工夫网络可能换了，也可能不要了
        guard canDownload() else { throw Trouble.metered }
        try Task.checkCancellation()
        let began = ContinuousClock.now
        defer { downloadTime = began.duration(to: .now) }
        // 先记下，半路没下成的也要删
        fetched = stream.cacheKey
        do {
            let done = try await Self.reading(over: wifi) { try await download(StreamSource(stream, url: url)) }
            guard !isClosed else { throw CancellationError() }
            return keep(done)
        } catch {
            // 已经不要了的，没有别人会来删
            if isClosed { cache.drop(key: stream.cacheKey) }
            throw error
        }
    }

    /// 要用网络的一步。没有 Wi-Fi，或者途中断过一下才没成的，等有了再来，不能当作这首歌做不了
    static func reading<T>(over wifi: () -> Int?, _ step: () async throws -> T) async throws -> T {
        let before = wifi()
        do { return try await step() } catch {
            if !error.isCancellation, before == nil || wifi() != before { throw Trouble.metered }
            throw error
        }
    }

    private func download(_ source: StreamSource) async throws -> StreamCache.Hold {
        let loader = StreamLoader(source: source, cache: cache, network: network)
        _ = try await loader.open()
        var last = (bytes: Int64(0), at: ContinuousClock.now)
        while true {
            if let done = cache.hold(key: source.key) { return done }
            guard canDownload() else { throw Trouble.metered }
            // 下好的读不出来，再等也没有
            guard !loader.isUnreadable else { throw Trouble.unreachable }
            let bytes = loader.keepFilling()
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
