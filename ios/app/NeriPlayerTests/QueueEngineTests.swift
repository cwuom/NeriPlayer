import AVFoundation
import Testing
@testable import NeriPlayer

/// 真的用系统播放器放本地生成的小文件，全程静音
@MainActor @Suite(.serialized)
struct QueueEngineTests {
    @MainActor
    private final class Listener: QueueEngineDelegate {
        var playing: [Int64: Bool] = [:]
        var events: [String] = []
        var details: [Int64: AudioDetails] = [:]

        func engine(_ engine: QueueEngine, token: Int64, playing: Bool, buffering: Bool) { self.playing[token] = playing }
        func engine(_ engine: QueueEngine, token: Int64, position: Int64, duration: Int64) {}
        func engine(_ engine: QueueEngine, didEnd token: Int64) { events.append("end \(token)") }
        func engine(_ engine: QueueEngine, didAdvanceTo token: Int64) { events.append("advance \(token)") }
        func engine(_ engine: QueueEngine, didFail token: Int64, message: String, isNetwork: Bool) { events.append("fail \(token) \(message)") }
        func engine(_ engine: QueueEngine, token: Int64, didRead details: AudioDetails) { self.details[token] = details }
    }

    private let listener = Listener()
    private let scratch = Scratch()
    private let engine: QueueEngine

    init() {
        engine = QueueEngine(cache: StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 20))
        engine.setMutedForTesting()
        engine.delegate = listener
    }

    private func track(_ token: Int64, seconds: Double = 8) throws -> EngineTrack {
        let url = scratch.folder.appending(path: "\(token)-\(UUID().uuidString).wav")
        let format = AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 2)!
        let file = try AVAudioFile(forWriting: url, settings: [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 16])
        let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(44_100 * seconds))!
        buffer.frameLength = buffer.frameCapacity
        for channel in 0..<2 { for index in 0..<Int(buffer.frameLength) { buffer.floatChannelData![channel][index] = 0.2 * sin(Float(index) * 0.06) } }
        try file.write(from: buffer)
        return EngineTrack(token: token, songKey: "song \(token)", location: .file(url))
    }

    /// 等到条件成立，最多五秒
    private func wait(_ what: Comment, until condition: () -> Bool) async throws {
        for _ in 0..<500 where !condition() { try await Task.sleep(for: .milliseconds(10)) }
        #expect(condition(), what)
    }

    @Test func startsQuietlyThenReachesFullVolume() async throws {
        engine.load(try track(1), startMs: 0, autoplay: true)
        #expect(engine.volumeForTesting == 0)
        try await wait("开始放") { listener.playing[1] == true }
        #expect(engine.volumeForTesting < 0.6)
        try await wait("音量回到原位") { engine.volumeForTesting == 1 }
    }

    @Test func realFormatIsReported() async throws {
        engine.load(try track(1), startMs: 0, autoplay: true)
        try await wait("读出格式") { listener.details[1] != nil }
        #expect(listener.details[1]?.text == "PCM · 16 bit · 44.1 kHz")
        #expect(listener.details[1]?.channels == 2)
    }

    @Test func pauseFadesOutAndResumingMidwayTurnsBack() async throws {
        engine.load(try track(1), startMs: 0, autoplay: true)
        try await wait("放起来") { listener.playing[1] == true && engine.volumeForTesting == 1 }
        engine.pause()
        #expect(listener.playing[1] == true, "淡出期间还在响")
        try await wait("淡到一半") { engine.volumeForTesting < 0.7 }
        engine.play()
        try await wait("又回到原位") { engine.volumeForTesting == 1 }
        #expect(listener.playing[1] == true)
        engine.pause()
        try await wait("停下") { listener.playing[1] == false }
        #expect(engine.volumeForTesting == 1, "停下后音量要还原，不然下次没声音")
    }

    /// 到点停下、又跳回开头时，不能漏出开头的一小段
    @Test func jumpingWhileFadingOutStopsAtOnce() async throws {
        engine.load(try track(1), startMs: 0, autoplay: true)
        try await wait("放起来") { listener.playing[1] == true && engine.volumeForTesting == 1 }
        engine.pause()
        engine.seek(0)
        try await wait("停下") { listener.playing[1] == false }
        try await Task.sleep(for: .milliseconds(600))
        #expect(engine.positionMs < 60, "停在 \(engine.positionMs)")
        #expect(engine.volumeForTesting == 1)
    }

    @Test func haltStopsAtOnce() async throws {
        engine.load(try track(1), startMs: 0, autoplay: true)
        try await wait("放起来") { listener.playing[1] == true }
        let position = engine.positionMs
        engine.halt()
        try await Task.sleep(for: .milliseconds(300))
        #expect(engine.positionMs - position < 120, "拔掉耳机不能接着响")
    }

    @Test func skippingWaitsForTheOldSongToFade() async throws {
        engine.load(try track(1), startMs: 0, autoplay: true)
        try await wait("放起来") { listener.playing[1] == true && engine.volumeForTesting == 1 }
        engine.giveWay()
        engine.load(try track(2), startMs: 3000, autoplay: true)
        #expect(listener.playing[2] == nil && engine.positionMs == 3000)
        try await wait("新歌放起来") { listener.playing[2] == true && engine.volumeForTesting == 1 }
        #expect(engine.positionMs >= 3000)
        #expect(listener.events.isEmpty, "\(listener.events)")
    }

    @Test func enqueuedSongFollowsWithoutFading() async throws {
        engine.load(try track(1, seconds: 2), startMs: 0, autoplay: true)
        engine.enqueueNext(try track(2, seconds: 2))
        try await wait("到下一首") { listener.events.contains("advance 2") }
        #expect(engine.volumeForTesting == 1)
        try await wait("放完") { listener.events.contains("end 2") }
        #expect(listener.events == ["advance 2", "end 2"])
    }

    @Test func skippingTwiceQuicklyLandsOnTheLastSong() async throws {
        engine.load(try track(1), startMs: 0, autoplay: true)
        engine.enqueueNext(try track(2))
        try await wait("放起来") { listener.playing[1] == true && engine.volumeForTesting == 1 }
        engine.skipToEnqueued()
        engine.enqueueNext(try track(3))
        #expect(listener.playing[2] == nil, "第一首还在淡出")
        engine.skipToEnqueued()
        try await wait("第三首放起来") { listener.playing[3] == true && engine.volumeForTesting == 1 }
        #expect(!listener.events.contains { $0.hasPrefix("fail") }, "\(listener.events)")
    }

    @Test func pausingDuringASkipKeepsTheNewSongPaused() async throws {
        engine.load(try track(1), startMs: 0, autoplay: true)
        engine.enqueueNext(try track(2))
        try await wait("放起来") { listener.playing[1] == true && engine.volumeForTesting == 1 }
        engine.skipToEnqueued()
        engine.pause()
        try await Task.sleep(for: .milliseconds(900))
        #expect(listener.playing[2] != true && engine.positionMs < 50)
        engine.play()
        try await wait("能再放起来") { listener.playing[2] == true && engine.volumeForTesting == 1 }
    }

    @Test func soundEffectsAttachWhilePlaying() async throws {
        engine.load(try track(1), startMs: 0, autoplay: true)
        try await wait("放起来") { listener.playing[1] == true }
        var values = SoundTarget.Values()
        values.levels = true
        values.semitones = 3
        engine.apply(values)
        try await Task.sleep(for: .milliseconds(500))
        engine.setRate(1.5)
        engine.seek(5000)
        try await Task.sleep(for: .milliseconds(700))
        #expect(listener.playing[1] == true && engine.positionMs > 5000)
        try await wait("放完") { listener.events.contains("end 1") }
    }
}
