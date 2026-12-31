import AVFoundation
import os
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

    /// 预处理时没有播放器，也没有人在听，要自己一直往后要到结尾
    @Test(.timeLimit(.minutes(1))) func aSongNobodyListensToIsDownloaded() async throws {
        let body = try song(), server = try await RangeServer(body), (loader, cache) = loader(server)
        _ = try await loader.open()
        while cache.completeFile(key: "song") == nil {
            _ = loader.keepFilling()
            try await Task.sleep(for: .milliseconds(20))
        }
        #expect(loader.keepFilling() == Int64(body.count))
        #expect(server.requests.withLock { $0.count } <= body.count >> 21 + 2)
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

    /// 只存了开头的歌，这次服务器只肯从头发整个文件：收一遍就齐了，不能当成要不来
    @Test(arguments: [false, true]) func aServerWithoutRangesStillFillsTheRest(isForTheRoom: Bool) async throws {
        let body = try song(), server = try await RangeServer(body, pace: 40 << 20), (loader, cache) = loader(server)
        _ = try await loader.open()
        server.manner.withLock { $0 = .wholeFile }
        if isForTheRoom {
            let length = Int64(body.count)
            for _ in 0..<300 where loader.available(from: length - 1_000, of: length) == 0 { try await Task.sleep(for: .milliseconds(20)) }
            #expect(loader.available(from: length - 1_000, of: length) == 1_000)
        } else {
            #expect(try await listen(loader) == 44_100 * 120)
        }
        for _ in 0..<100 where cache.completeFile(key: "song") == nil { try await Task.sleep(for: .milliseconds(20)) }
        #expect(try Data(contentsOf: try #require(cache.completeFile(key: "song"))) == body)
        // 开头一次，被拒的一次，从头收的一次
        #expect(server.requests.withLock { $0.count } == 3)
        let sent = server.sent.withLock { $0 }
        #expect(sent < body.count + 6 << 20, "sent \(sent) of \(body.count)")
    }

    /// 播放器自己在从头收整个文件时，听歌的等它就好，不能同时收两遍
    @Test @MainActor func theWholeFileIsNotFetchedTwice() async throws {
        let body = try song(), server = try await RangeServer(body, pace: 10 << 20), (loader, cache) = loader(server)
        _ = try await loader.open()
        server.manner.withLock { $0 = .wholeFile }
        let player = AVPlayer(playerItem: AVPlayerItem(asset: loader.makeAsset()))
        player.isMuted = true
        player.play()
        for _ in 0..<100 where loader.supply.received < 1 << 20 { try await Task.sleep(for: .milliseconds(20)) }
        let before = server.requests.withLock { $0.count }
        #expect(try await listen(loader) == 44_100 * 120)
        #expect(server.requests.withLock { $0.count } - before <= 2)
        #expect(try Data(contentsOf: try #require(cache.completeFile(key: "song"))) == body)
        player.replaceCurrentItem(with: nil)
    }

    /// 播放器那边一直有数据来，不等于听歌的要的那一段也通了：照样越歇越久，几次不成就说出来
    @Test @MainActor func aDeadPartIsNotAskedForFasterWhileTheRestPlays() async throws {
        let body = try song(), server = try await RangeServer(body, pace: 1 << 20), (loader, _) = loader(server), dead = body.count * 2 / 3
        _ = try await loader.open()
        server.refused.withLock { $0 = dead..<dead + 1 << 20 }
        let player = AVPlayer(playerItem: AVPlayerItem(asset: loader.makeAsset()))
        player.isMuted = true
        player.play()
        for _ in 0..<100 where loader.supply.received < 300_000 { try await Task.sleep(for: .milliseconds(20)) }
        let limit = ContinuousClock.now + .seconds(13)
        while !loader.isOutOfReach, .now < limit {
            #expect(loader.read(at: Int64(dead), count: 1_000, asks: true) == nil)
            try await Task.sleep(for: .milliseconds(40))
        }
        #expect(loader.isOutOfReach)
        let asked = server.requests.withLock { $0.filter { $0.lowerBound == dead }.count }
        #expect(asked >= 5 && asked <= 8, "asked \(asked) times")
        // 别处照样要得来
        for _ in 0..<50 where loader.read(at: Int64(dead) + 3 << 20, count: 1_000, asks: true) == nil { try await Task.sleep(for: .milliseconds(20)) }
        #expect(loader.read(at: Int64(dead) + 3 << 20, count: 1_000, asks: false) != nil)
        #expect(!loader.supply.isAbandoned)
        player.replaceCurrentItem(with: nil)
    }

    /// 开头都读不出来的，马上就说，不能一直等
    @Test func aCacheWithoutItsStartIsGivenUp() async throws {
        let body = try song(), server = try await RangeServer(body), folder = scratch.folder.appending(path: "cache")
        _ = try await loader(server).0.open()
        for _ in 0..<100 where try FileManager.default.contentsOfDirectory(atPath: folder.path).count < 2 { try await Task.sleep(for: .milliseconds(20)) }
        let file = try #require(try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil).first { $0.pathExtension == "wav" })
        #expect(truncate(file.path, 0) == 0)
        let (loader, _) = loader(server), limit = ContinuousClock.now + .seconds(5)
        _ = try? await loader.open()
        #expect(throws: SongDecoder.Trouble.unsupported) { try SongDecoder(.stream(loader)) { .now > limit } }
        #expect(.now < limit)
        // 下次再放就从头下好了
        #expect(try await self.loader(server).0.open().start == body.prefix(64))
    }

    /// 播放器和听歌的都要不来，后来播放器先通了：不用歇满，马上再试一次
    @Test @MainActor func aRestEndsWhenThePlayerGetsThrough() async throws {
        let body = try song(), server = try await RangeServer(body), (loader, _) = loader(server), place = Int64(body.count / 2)
        _ = try await loader.open()
        server.manner.withLock { $0 = .refuses }
        for _ in 0..<600 where !loader.isOutOfReach {
            _ = loader.read(at: place, count: 1_000, asks: true)
            try await Task.sleep(for: .milliseconds(20))
        }
        try #require(loader.isOutOfReach)
        server.manner.withLock { $0 = .ranges }
        let player = AVPlayer(playerItem: AVPlayerItem(asset: loader.makeAsset()))
        player.isMuted = true
        let began = ContinuousClock.now
        for _ in 0..<200 where loader.isOutOfReach { try await Task.sleep(for: .milliseconds(10)) }
        #expect(!loader.isOutOfReach && began.duration(to: .now) < .seconds(2))
        player.replaceCurrentItem(with: nil)
    }

    /// 一直要不来以后，服务器改成从头发整个文件：还没收到的地方是在路上，不能说成要不来
    @Test func theRestIsOnItsWayOnceTheWholeFileComes() async throws {
        let body = try song(), server = try await RangeServer(body), (loader, _) = loader(server)
        _ = try await loader.open()
        server.manner.withLock { $0 = .refuses }
        for _ in 0..<600 where !loader.isOutOfReach {
            _ = loader.read(at: 4 << 20, count: 1_000, asks: true)
            try await Task.sleep(for: .milliseconds(20))
        }
        try #require(loader.isOutOfReach)
        // 停在要不来的那处之前，等的正是它
        server.ceiling.withLock { $0 = 3 << 20 }
        server.manner.withLock { $0 = .wholeFile }
        for _ in 0..<300 where loader.isOutOfReach {
            loader.askAgain()
            try await Task.sleep(for: .milliseconds(50))
        }
        try #require(!loader.isOutOfReach)
        for place in [4, 12] as [Int64] {
            guard case .coming = loader.answer(at: place << 20, count: 1_000, isUnpacked: false, asks: true) else { Issue.record("还在收，不是要不来"); return }
        }
        server.ceiling.withLock { $0 = .max }
        #expect(try await listen(loader) == 44_100 * 120)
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

    /// 读不出来的只丢掉那一段；文件短了一截的，后面的都不算；坏到开头的，头也要重来
    @Test func whatCannotBeReadIsForgotten() throws {
        let entry = CacheEntry(info: .init(key: "song", fileName: "song"), directory: scratch.folder)
        entry.describe(length: 400_000, mimeType: nil)
        try entry.write(Data(repeating: 1, count: 300_000), at: 0)
        try entry.prepareHead(length: 1_000)
        entry.forget(100_000..<120_000)
        #expect(entry.info.ranges.spans == [.init(start: 0, end: 100_000), .init(start: 120_000, end: 300_000)] && entry.info.isHeadReady)
        #expect(truncate(entry.fileURL.path, 90_000) == 0)
        entry.forget(150_000..<160_000)
        #expect(entry.info.ranges.spans == [.init(start: 0, end: 90_000)] && entry.info.isHeadReady)
        entry.forget(10..<20)
        #expect(!entry.info.isHeadReady && entry.info.contentLength == 400_000)
    }

    /// 收全了说一次；坏了一段又补齐的，要再说一次
    @Test func aRepairedSongIsAnnouncedAgain() throws {
        let times = OSAllocatedUnfairLock(initialState: 0)
        let entry = CacheEntry(info: .init(key: "song", fileName: "song"), directory: scratch.folder) { times.withLock { $0 += 1 } }
        entry.describe(length: 200_000, mimeType: nil)
        try entry.write(Data(repeating: 1, count: 200_000), at: 0)
        try entry.prepareHead(length: 1_000)
        #expect(times.withLock { $0 } == 1)
        entry.forget(100_000..<120_000)
        try entry.write(Data(repeating: 1, count: 10_000), at: 100_000)
        #expect(times.withLock { $0 } == 1)
        try entry.write(Data(repeating: 1, count: 10_000), at: 110_000)
        #expect(times.withLock { $0 } == 2)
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
