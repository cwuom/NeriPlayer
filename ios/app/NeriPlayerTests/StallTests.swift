import AVFoundation
import Testing
@testable import NeriPlayer

/// 停了很久再接着放，后面的数据要不来时不能一直转圈
@MainActor @Suite(.serialized)
struct StallTests {
    @MainActor
    private final class Listener: QueueEngineDelegate {
        var isPlaying = false
        var isBuffering = false
        var failures: [(token: Int64, message: String, isNetwork: Bool)] = []
        var position: Int64 = 0

        func engine(_ engine: QueueEngine, token: Int64, playing: Bool, buffering: Bool) { (isPlaying, isBuffering) = (playing, buffering) }
        func engine(_ engine: QueueEngine, token: Int64, position: Int64, duration: Int64) { self.position = position }
        func engine(_ engine: QueueEngine, didEnd token: Int64) {}
        func engine(_ engine: QueueEngine, didAdvanceTo token: Int64) {}
        func engine(_ engine: QueueEngine, didFail token: Int64, message: String, isNetwork: Bool) { failures.append((token, message, isNetwork)) }
        func engine(_ engine: QueueEngine, token: Int64, didRead details: AudioDetails) {}
    }

    private let listener = Listener()
    private let scratch = Scratch()
    private let engine: QueueEngine

    init() {
        engine = QueueEngine(cache: StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 30))
        engine.setMutedForTesting()
        engine.delegate = listener
    }

    /// 一分钟的立体声，每秒 176400 字节
    private static let bytesPerSecond = 176_400

    private func song() throws -> Data {
        let url = scratch.folder.appending(path: "song.wav"), frames = 44_100 * 60
        let file = try AVAudioFile(forWriting: url, settings: [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 16])
        let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: AVAudioFrameCount(frames))!
        buffer.frameLength = buffer.frameCapacity
        for channel in 0..<2 { for frame in 0..<frames { buffer.floatChannelData![channel][frame] = 0.2 * sin(Float(frame) * 0.06) } }
        try file.write(from: buffer)
        file.close()
        return try Data(contentsOf: url)
    }

    private func track(_ server: RangeServer, token: Int64 = 1) -> EngineTrack {
        EngineTrack(token: token, songKey: "song", location: .stream(StreamSource(key: "song", url: server.url, fileExtension: "wav")))
    }

    private func wait(_ what: Comment, seconds: Double = 12, until condition: () -> Bool) async throws {
        for _ in 0..<Int(seconds * 50) where !condition() { try await Task.sleep(for: .milliseconds(20)) }
        #expect(condition(), what)
    }

    /// 放起来再停下，手里只有六秒的声音
    private func playThenPause(_ server: RangeServer) async throws {
        server.ceiling.withLock { $0 = Self.bytesPerSecond * 6 }
        engine.load(track(server), startMs: 0, autoplay: true)
        try await wait("放起来") { listener.isPlaying && engine.positionMs > 1_000 }
        engine.pause()
        try await wait("停下") { !listener.isPlaying }
    }

    @Test func anExpiredAddressAfterALongPauseIsReported() async throws {
        let server = try await RangeServer(song())
        try await playThenPause(server)
        server.manner.withLock { $0 = .refuses }
        server.dropConnections()
        try await Task.sleep(for: .seconds(2))
        #expect(listener.failures.isEmpty, "停着的时候没有人在等，不用去换地址")

        let paused = engine.positionMs
        engine.play()
        try await wait("放完存着的就说出来", seconds: 20) { !listener.failures.isEmpty }
        let failure = try #require(listener.failures.first)
        #expect(failure.token == 1 && !failure.isNetwork && failure.message.contains("403"), "\(failure)")
        #expect(listener.position > paused, "存着的那几秒要先放完")
        #expect(abs(listener.position - engine.positionMs) < 100, "接着放的地方要准")

        // 换了新地址，从断开的地方接着放
        server.manner.withLock { $0 = .ranges }
        server.ceiling.withLock { $0 = .max }
        let place = listener.position
        engine.load(track(server, token: 2), startMs: place, autoplay: true)
        try await wait("又放起来") { listener.isPlaying && engine.positionMs > place + 1_000 }
        #expect(listener.failures.count == 1)
    }

    /// 连接断在半路，对方也不说一声
    @Test func aSilentServerIsNotWaitedForForever() async throws {
        engine.patience = StallWatch.Patience(tick: .milliseconds(200))
        let server = try await RangeServer(song())
        try await playThenPause(server)
        server.manner.withLock { $0 = .silent }
        engine.play()
        try await wait("说出来", seconds: 20) { !listener.failures.isEmpty }
        #expect(listener.failures.first?.isNetwork == true, "\(listener.failures)")
    }

    /// 停着的时候连接已经死了，再按播放时马上重连，听的人不会察觉
    @Test func aDeadConnectionIsReplacedOnPlay() async throws {
        engine.patience = StallWatch.Patience(silence: .seconds(1))
        let server = try await RangeServer(song())
        try await playThenPause(server)
        server.manner.withLock { $0 = .silent }
        try await Task.sleep(for: .seconds(1.5))
        server.manner.withLock { $0 = .ranges }
        server.ceiling.withLock { $0 = .max }
        let asked = server.requests.withLock { $0.count }, place = engine.positionMs
        engine.play()
        try await wait("马上重新要", seconds: 2) { server.requests.withLock { $0.count } > asked }
        try await wait("一直放下去", seconds: 15) { engine.positionMs > place + 8_000 }
        #expect(listener.failures.isEmpty, "\(listener.failures)")
    }

    /// 网络慢，但一直有数据来，只能算在缓冲
    @Test func aSlowServerIsLeftAlone() async throws {
        engine.patience = StallWatch.Patience(tick: .milliseconds(100))
        let server = try await RangeServer(song(), pace: Self.bytesPerSecond / 4)
        engine.load(track(server), startMs: 0, autoplay: true)
        try await Task.sleep(for: .seconds(8))
        #expect(listener.failures.isEmpty, "\(listener.failures)")
    }

    /// 冷启动从断点接着放：声音的使用权先到，歌还没加载出来，也要一直看着
    @Test func aRestoredPositionIsWatchedToo() async throws {
        engine.patience = StallWatch.Patience(tick: .milliseconds(50))
        let server = try await RangeServer(song())
        server.manner.withLock { $0 = .silent }
        engine.hold()
        engine.load(track(server), startMs: 20_000, autoplay: true)
        try await Task.sleep(for: .milliseconds(300))
        engine.release()
        // 桥接层听到在缓冲，才会去申请后台时间
        try await wait("说在缓冲") { listener.isBuffering }
        try await wait("说出来") { !listener.failures.isEmpty }
        #expect(engine.positionMs == 20_000)
    }

    /// 前面有一处没要来，跳到别处以后和它没有关系了
    @Test func aFailureBeforeAJumpIsForgotten() async throws {
        let server = try await RangeServer(song())
        try await playThenPause(server)
        server.manner.withLock { $0 = .refuses }
        server.dropConnections()
        engine.play()
        try await wait("快放完时又来要，没要到") { server.requests.withLock { $0.count { $0.lowerBound > 0 && $0.lowerBound < 5_000_000 } } > 1 }
        server.manner.withLock { $0 = .ranges }
        server.ceiling.withLock { $0 = .max }
        engine.seek(40_000)
        try await wait("在新的地方放起来") { listener.isPlaying && engine.positionMs > 41_500 }
        #expect(listener.failures.isEmpty, "\(listener.failures)")
    }

    /// 停着的不催，按了暂停也不再算卡住
    @Test func aPausedSongIsNeverReported() async throws {
        engine.patience = StallWatch.Patience(tick: .milliseconds(50))
        let server = try await RangeServer(song())
        server.manner.withLock { $0 = .silent }
        engine.load(track(server), startMs: 0, autoplay: true)
        try await Task.sleep(for: .milliseconds(500))
        engine.pause()
        try await Task.sleep(for: .seconds(3))
        #expect(listener.failures.isEmpty, "\(listener.failures)")
        engine.play()
        try await wait("再按播放又开始看着") { !listener.failures.isEmpty }
    }
}

/// 看门狗只看几个数，怎么判断单独测
struct StallWatchTests {
    private func signs(_ position: Double = 10, received: Int64 = 0, ahead: Double = 0, isAbandoned: Bool = false, token: Int64 = 1) -> StallWatch.Signs {
        StallWatch.Signs(token: token, position: position, bufferedTo: position + ahead, ahead: ahead, received: received, isReady: true, isAbandoned: isAbandoned)
    }

    private func looks(_ count: Int, _ sign: (Int) -> StallWatch.Signs) -> Int? {
        var watch = StallWatch()
        return (1...count).first { ![.waiting, .ready].contains(watch.look(sign($0))) }
    }

    @Test func abandonedBufferIsLostSoon() {
        #expect(looks(100) { _ in signs(isAbandoned: true) } == 2)
        // 只出现一下，播放器马上又去要了
        #expect(looks(20) { signs(received: Int64($0), isAbandoned: $0 % 2 == 0) } == nil)
    }

    @Test func nothingHappeningIsStuck() { #expect(looks(100) { _ in signs() } == 51) }

    @Test func anythingMovingIsWaiting() {
        #expect(looks(200) { signs(received: Int64($0 / 20)) } == nil)
        #expect(looks(200) { signs(Double($0 / 20)) } == nil)
    }

    /// 网速跟不上时攒了不少还在等，先直接放，推了也不动才算卡死
    @Test func plentyBufferedIsPlayedFirst() {
        var watch = StallWatch()
        let verdicts = (1...32).map { watch.look(signs(received: Int64($0), ahead: 30)) }
        #expect(verdicts.firstIndex(of: .ready) == 15 && verdicts.filter { $0 == .ready }.count == 1)
        #expect(verdicts.firstIndex(of: .stuck) == 31)
    }

    @Test func aNewSongStartsOver() { #expect(looks(100) { signs(token: Int64($0 / 20)) } == nil) }
}
