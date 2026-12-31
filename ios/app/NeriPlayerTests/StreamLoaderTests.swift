import AVFoundation
import Testing
@testable import NeriPlayer

/// 听整首歌的那几处和播放器共用一份下载：要得快，也不重复下
@Suite(.serialized)
struct StreamLoaderTests {
    private let scratch = Scratch()

    /// 一段立体声噪音，约 21 MB
    private func song() throws -> Data {
        let url = scratch.folder.appending(path: "song.wav"), frames = 44_100 * 120
        let file = try AVAudioFile(forWriting: url, settings: [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 16])
        let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: AVAudioFrameCount(frames))!
        buffer.frameLength = buffer.frameCapacity
        for channel in 0..<2 { for frame in 0..<frames { buffer.floatChannelData![channel][frame] = Float((frame * 7919 + channel * 31) % 2_000 - 1_000) / 4_000 } }
        try file.write(from: buffer)
        file.close()
        return try Data(contentsOf: url)
    }

    private func loader(_ server: RangeServer) -> (StreamLoader, StreamCache) {
        let cache = StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 30)
        return (StreamLoader(source: StreamSource(key: "song", url: server.url, fileExtension: "wav"), cache: cache, network: StreamNetwork(queue: cache.queue, isLocal: true)), cache)
    }

    @concurrent
    private func listen(_ loader: StreamLoader) async throws -> Int {
        let decoder = try SongDecoder(.stream(loader)) { false }
        var chunk = [Float](repeating: 0, count: decoder.rate * 2), total = 0
        while true {
            let count = try decoder.read(from: Int64(total), count: decoder.rate, into: &chunk)
            total += count
            if count < decoder.rate { return total }
        }
    }

    @Test func aWholeSongTakesFewRequests() async throws {
        let body = try song(), server = try await RangeServer(body), (loader, cache) = loader(server)
        _ = try await loader.open()
        #expect(try await listen(loader) == 44_100 * 120)
        let requests = server.requests.withLock { $0 }
        // 一次两兆，再加开头的一小段。要得太碎，网上来回等的时间比下载还长
        #expect(requests.count <= body.count >> 21 + 2)
        #expect(requests.reduce(0) { $0 + $1.count } == body.count)
        #expect(try Data(contentsOf: try #require(cache.completeFile(key: "song"))) == body)
    }

    /// 播放器和听歌的同时要，同一段只下一次
    @Test @MainActor func sharesTheDownloadWithThePlayer() async throws {
        let body = try song(), server = try await RangeServer(body, pace: 20 << 20), (loader, cache) = loader(server)
        let player = AVPlayer(playerItem: AVPlayerItem(asset: loader.makeAsset()))
        player.isMuted = true
        _ = try await loader.open()
        async let heard = listen(loader)
        player.play()
        #expect(try await heard == 44_100 * 120)
        for _ in 0..<100 where player.currentTime().seconds < 0.3 { try await Task.sleep(for: .milliseconds(50)) }
        #expect(player.currentTime().seconds >= 0.3)
        player.replaceCurrentItem(with: nil)
        // 播放器常常先要到结尾，马上又取消重要，所以数真正传出去的。两边刚好同时开口的那一下可能重一点
        let sent = server.sent.withLock { $0 }
        #expect(sent >= body.count && sent < body.count + 4 << 20, "sent \(sent) of \(body.count)")
        #expect(try Data(contentsOf: try #require(cache.completeFile(key: "song"))) == body)
    }

    /// 要的是中间，来的却是开头那一段。存下来的话，这首歌以后一直是坏的
    @Test func aPartFromTheWrongPlaceIsNotKept() async throws {
        let body = try song(), server = try await RangeServer(body), (loader, _) = loader(server)
        _ = try await loader.open()
        server.manner.withLock { $0 = .alwaysFirst }
        let place = Int64(body.count / 2)
        for _ in 0..<20 where loader.read(at: place, count: 1_000, asks: true) == nil { try await Task.sleep(for: .milliseconds(50)) }
        #expect(loader.read(at: place, count: 1_000, asks: false) == nil)
        server.manner.withLock { $0 = .ranges }
        for _ in 0..<100 where loader.read(at: place, count: 1_000, asks: true) == nil { try await Task.sleep(for: .milliseconds(50)) }
        #expect(loader.read(at: place, count: 1_000, asks: false) == body[Int(place)..<Int(place) + 1_000])
    }

    /// 播放器自己要数据时也一样：总发开头的服务器，要几遍就该算了
    @Test @MainActor func thePlayerStopsAskingAServerThatOnlySendsTheStart() async throws {
        let body = try song(), server = try await RangeServer(body), (loader, _) = loader(server)
        _ = try await loader.open()
        server.manner.withLock { $0 = .alwaysFirst }
        let player = AVPlayer(playerItem: AVPlayerItem(asset: loader.makeAsset()))
        player.isMuted = true
        player.play()
        for _ in 0..<40 where server.requests.withLock({ $0.count }) < 2 { try await Task.sleep(for: .milliseconds(50)) }
        try await Task.sleep(for: .seconds(2))
        let asked = server.requests.withLock { $0.count }
        #expect(asked >= 2 && asked <= 12, "asked \(asked) times")
        player.replaceCurrentItem(with: nil)
    }

    /// 系统有时不说一声就把正在传的掐断，要当成断线接着要
    @Test @MainActor func aTransferCutByTheSystemGoesOn() async throws {
        let body = try song(), server = try await RangeServer(body, pace: 2 << 20)
        let cache = StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 30), network = StreamNetwork(queue: cache.queue, isLocal: true)
        let loader = StreamLoader(source: StreamSource(key: "song", url: server.url, fileExtension: "wav"), cache: cache, network: network)
        let player = AVPlayer(playerItem: AVPlayerItem(asset: loader.makeAsset()))
        player.isMuted = true
        player.play()
        for _ in 0..<200 where player.currentTime().seconds < 1 { try await Task.sleep(for: .milliseconds(50)) }
        let before = loader.supply.received
        network.cutForTesting()
        for _ in 0..<100 where loader.supply.received < before + 4 << 20 { try await Task.sleep(for: .milliseconds(50)) }
        #expect(loader.supply.received >= before + 4 << 20 && !loader.supply.isAbandoned)
        player.replaceCurrentItem(with: nil)
    }

    /// 文件头修正过以后，再从头来的数据不能把它盖回去
    @Test func whatIsStoredIsNotWrittenAgain() throws {
        let entry = CacheEntry(info: .init(key: "song", fileName: "song"), directory: scratch.folder)
        try entry.write(Data(repeating: 1, count: 100), at: 0)
        try entry.write(Data(repeating: 2, count: 250), at: 0)
        try entry.write(Data(repeating: 3, count: 50), at: 200)
        try entry.write(Data(repeating: 4, count: 100), at: 200)
        #expect(try entry.read(at: 0, count: 400) == Data(repeating: 1, count: 100) + Data(repeating: 2, count: 150) + Data(repeating: 4, count: 50))
        #expect(entry.info.ranges.covers(0..<300))
    }

    /// 有的服务器要整首转完才说有多长。不等了就马上走，还在等的不受影响
    @Test(.timeLimit(.minutes(1))) func givingUpOnTheHeadDoesNotWaitForTheServer() async throws {
        let body = try song(), server = try await RangeServer(body), (loader, _) = loader(server)
        server.manner.withLock { $0 = .silent }
        let first = Task { try await loader.open() }, second = Task { try await loader.open() }
        for _ in 0..<200 where server.requests.withLock({ $0.isEmpty }) { try await Task.sleep(for: .milliseconds(10)) }
        let began = ContinuousClock.now
        first.cancel()
        await #expect(throws: CancellationError.self) { _ = try await first.value }
        #expect(began.duration(to: .now) < .seconds(2))
        // 还有一个在等，不该断开重连
        #expect(server.requests.withLock { $0.count } == 1)
        second.cancel()
        await #expect(throws: CancellationError.self) { _ = try await second.value }
        // 都走了才断开，下次重新要
        server.manner.withLock { $0 = .ranges }
        #expect(try await loader.open().length == Int64(body.count))
        #expect(server.requests.withLock { $0.count } == 2)
    }

    /// 地址过期以后不能一直等下去，也不能一直催。说成功了却没有内容的也一样
    @Test(arguments: [RangeServer.Manner.refuses, .sendsNothing]) func listeningGivesUpOnADeadAddress(_ manner: RangeServer.Manner) async throws {
        let body = try song(), server = try await RangeServer(body), (loader, _) = loader(server)
        _ = try await loader.open()
        server.manner.withLock { $0 = manner }
        await #expect(throws: SongDecoder.Trouble.unreachable) { try await listen(loader) }
        #expect(loader.isOutOfReach)
        let asked = server.requests.withLock { $0.count }
        #expect(asked <= 8)
        // 人声分离给下一首做准备时每隔一会儿就来要一次，也不能照着这么快去催
        for _ in 0..<60 where loader.read(at: 1 << 20, count: 1_000, asks: true) == nil { try await Task.sleep(for: .milliseconds(50)) }
        #expect(server.requests.withLock { $0.count } - asked <= 1)
        // 通了以后播放器可能停着，不会再来要，听歌的自己也能问出来
        server.manner.withLock { $0 = .ranges }
        for _ in 0..<400 where loader.isOutOfReach {
            loader.askAgain()
            try await Task.sleep(for: .milliseconds(50))
        }
        #expect(!loader.isOutOfReach)
        #expect(server.requests.withLock { $0.count } - asked <= 2)
    }
}
