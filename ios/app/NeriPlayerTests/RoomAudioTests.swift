import AVFoundation
import NeriCore
import Testing
@testable import NeriPlayer

struct AudioContainerTests {
    @Test(arguments: [
        ("ID3\u{04}", AudioContainer.mp3), ("fLaC", .flac), ("OggS", .ogg), ("RIFF\0\0\0\0WAVEfmt ", .wave), ("\0\0\0\u{18}ftypM4A ", .mp4)
    ])
    func readsTheFirstBytes(head: String, type: AudioContainer) { #expect(AudioContainer(head: Data(head.utf8)) == type) }

    @Test func tellsAacFramesFromMp3Frames() {
        #expect(AudioContainer(head: Data([0xFF, 0xF1, 0x50, 0x80])) == .aac)
        #expect(AudioContainer(head: Data([0xFF, 0xFB, 0x90, 0x64])) == .mp3)
        #expect(AudioContainer(head: Data([0x1A, 0x45, 0xDF, 0xA3])) == .webm)
        #expect(AudioContainer(head: Data()) == nil)
        #expect(AudioContainer(head: Data("RIFF\0\0\0\0AVI ".utf8)) == nil)
    }

    @Test func understandsWhatAndroidSends() {
        #expect(AudioContainer(mimeType: "audio/mp4; codecs=\"mp4a.40.2\"")?.fileExtension == "m4a")
        #expect(AudioContainer(mimeType: "audio/MPEG")?.fileExtension == "mp3")
        #expect(AudioContainer(mimeType: "application/octet-stream") == nil)
    }
}

/// 真的按约好的时刻放本地生成的小文件，全程静音
@MainActor @Suite(.serialized)
struct RoomOutputTests {
    @MainActor
    private final class Listener: LanOutputListener {
        var events: [String] = []
        func onOutputChanged() {}
        func onOutputStalled() { events.append("stalled") }
        func onOutputEnded() { events.append("ended") }
        func onOutputFailed() { events.append("failed") }
    }

    private let listener = Listener()
    private let scratch = Scratch()
    private let output: RoomOutput
    private let cache: StreamCache

    init() {
        cache = StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 20)
        output = RoomOutput(listener: listener, cache: cache, network: StreamNetwork(queue: cache.queue, isLocal: true), claimSession: { true }, onClosed: {})
        output.setGain(gain: 0)
    }

    private func load(seconds: Double, at positionMs: Int64) async throws -> String? {
        let url = scratch.folder.appending(path: "\(UUID().uuidString).wav")
        let format = AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 2)!
        let file = try AVAudioFile(forWriting: url, settings: [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 16])
        let silence = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(44_100 * seconds))!
        silence.frameLength = silence.frameCapacity
        try file.write(from: silence)
        // 收好尾，文件头里才有正确的长度
        file.close()
        let stream = ResolvedStream(
            url: url.path, headers: [:], mimeType: nil, fileExtension: "wav", contentLength: 0, bitrateKbps: 0, cacheKey: url.path, isLocalFile: true, isKept: false, isPreview: false,
            quality: nil, levelId: nil, levelName: nil, resolvedAtMs: 0, videoId: nil, videoPart: 0, replacement: nil, roomUrl: nil, isLive: false
        )
        let audio = try await RoomAudioFile.open(stream, cache: cache, network: StreamNetwork(queue: cache.queue))
        #expect(audio.mimeType == "audio/wav")
        #expect(audio.available(offset: 100) == audio.lengthBytes - 100)
        let sound = LanSound(mediaId: "test", mimeType: audio.mimeType, lengthBytes: audio.lengthBytes, url: "", token: "", file: audio)
        return await withCheckedContinuation { continuation in output.load(sound: sound, positionMs: positionMs) { continuation.resume(returning: $0) } }
    }

    @Test func startsAtTheAgreedMoment() async throws {
        #expect(try await load(seconds: 20, at: 5_000) == nil)
        #expect(output.durationMs() == 20_000)
        #expect(abs(output.exactPositionMs() - 5_000) < 1)
        #expect(!output.isPlaying())
        let began = ContinuousClock.now
        output.start(positionMs: 5_000, delayMs: 400)
        try await Task.sleep(for: .milliseconds(1_400))
        let passed = Double((ContinuousClock.now - began) / .milliseconds(1))
        #expect(output.isPlaying())
        // 约好的时刻是 0.4 秒以后，进度应该正好从那时走起
        #expect(abs(output.exactPositionMs() - (5_000 + passed - 400)) < 30)
        output.pause()
        #expect(!output.isPlaying())
        output.close()
        #expect(listener.events.isEmpty)
    }

    @Test func movesWithoutLoadingAgainAndTellsWhenItEnds() async throws {
        #expect(try await load(seconds: 6, at: 0) == nil)
        let isReady = await withCheckedContinuation { continuation in output.cue(positionMs: 5_300) { continuation.resume(returning: $0.boolValue) } }
        #expect(isReady)
        output.start(positionMs: 5_300, delayMs: 50)
        for _ in 0..<60 where listener.events.isEmpty { try await Task.sleep(for: .milliseconds(50)) }
        #expect(listener.events == ["ended"])
        output.close()
    }

    @Test func saysWhyASoundCannotBePlayed() async throws {
        let url = scratch.folder.appending(path: "broken.wav")
        try Data(repeating: 7, count: 5_000).write(to: url)
        let sound = LanSound(mediaId: "broken", mimeType: "audio/wav", lengthBytes: 5_000, url: "", token: "", file: BrokenFile(path: url.path))
        // 不认得的那份没有地址可取，只会说打不开
        let problem: String? = await withCheckedContinuation { continuation in output.load(sound: sound, positionMs: 0) { continuation.resume(returning: $0) } }
        #expect(problem == "SOURCE")
        output.close()
    }

    private final class BrokenFile: LanAudioFile {
        let path: String
        let mimeType = "audio/wav"
        let lengthBytes: Int64 = 5_000
        init(path: String) { self.path = path }
        func available(offset: Int64) -> Int64 { lengthBytes - offset }
        func close() {}
    }
}
