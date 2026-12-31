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

/// 苹果会替没写明的 AAC 多裁一段，别的设备不裁。裁了多少要说得准，写明了的不能再动
struct GuessedTrimTests {
    private final class Token {}
    private let scratch = Scratch()

    private func write(_ name: String, _ format: AudioFormatID) throws -> URL {
        let url = scratch.folder.appending(path: name), sound = AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 2)!
        let file = try AVAudioFile(forWriting: url, settings: [AVFormatIDKey: format, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2])
        let silence = AVAudioPCMBuffer(pcmFormat: sound, frameCapacity: 88_200)!
        silence.frameLength = silence.frameCapacity
        try file.write(from: silence)
        file.close()
        return url
    }

    private nonisolated static func honors(_ data: Data) -> Bool? {
        Mp4Header.honorsDelay { offset, count in Int(offset) + count <= data.count ? data.subdata(in: Int(offset)..<Int(offset) + count) : nil }
    }

    private func trim(_ url: URL) async throws -> Double {
        let data = try Data(contentsOf: url)
        return await GuessedTrim.length(in: AVURLAsset(url: url)) { Self.honors(data) }.seconds * 44_100
    }

    @Test func onlyAacWithoutANoteIsCutByGuessing() async throws {
        let bare = try write("bare.aac", kAudioFormatMPEG4AAC), noted = try write("noted.m4a", kAudioFormatMPEG4AAC), wave = try write("wave.wav", kAudioFormatLinearPCM)
        #expect(try await trim(bare).rounded() == 2_112)
        #expect(try await trim(noted) == 0)
        #expect(try await trim(wave) == 0)
        // 分段的文件，B 站和 YouTube 给的就是这种
        let fragments = try #require(Bundle(for: Token.self).url(forResource: "fragments", withExtension: "m4a"))
        #expect(try await trim(fragments).rounded() == 2_112)
        // 看不出来的不动
        #expect(await GuessedTrim.length(in: AVURLAsset(url: fragments)) { nil } == .zero)
    }

    private enum Mark: String { case edits, group, smpb, mvex, groupInPieces }

    /// 每种写法系统认不认，都是拿真的文件试出来的
    @Test(arguments: [
        ("edits group", true), ("edits", false), ("edits smpb", false), ("group", false), ("smpb", true), ("", false),
        ("mvex edits group", true), ("mvex edits groupInPieces", true), ("mvex edits", false), ("mvex groupInPieces", false), ("mvex smpb", false)
    ])
    func knowsWhenTheSystemFollowsTheFile(marks: String, isHonored: Bool) {
        let marks = Set(marks.split(separator: " ").compactMap { Mark(rawValue: String($0)) })
        let edits = box("edts", box("elst", Data(count: 20))), group = box("sbgp", Data(count: 20))
        func track(_ kind: String, _ marks: Set<Mark>) -> Data {
            box("trak", header(kind) + (marks.contains(.edits) ? edits : Data()) + media(kind, marks.contains(.group) ? group : Data()))
        }
        let rest = (marks.contains(.smpb) ? box("udta", Data("iTunSMPB".utf8)) : Data()) + (marks.contains(.mvex) ? box("mvex", Data(count: 8)) : Data())
        let start = box("ftyp", Data(count: 12)), movie = track("soun", marks) + rest, sound = box("mdat", Data(count: 5_000))
        let pieces = box("sidx", Data(count: 40)) + box("moof", piece("soun", marks.contains(.groupInPieces) ? group : Data())) + sound
        #expect(Self.honors(start + box("moov", movie) + pieces) == isHonored)
        // 长度也可以用 8 字节写
        #expect(Self.honors(start + big(1, 4) + Data("moov".utf8) + big(movie.count + 16, 8) + movie + pieces) == isHonored)
        // 画面那一轨写了什么都不算
        #expect(Self.honors(start + box("moov", track("vide", [.edits, .group]) + movie) + pieces) == isHonored)
        // 分段的文件里，画面那一轨写在同一段或者自己的一段里，也都不算
        for shared in [box("moof", piece("vide", group) + piece("soun", marks.contains(.groupInPieces) ? group : Data())), box("moof", piece("vide", group)) + sound + pieces] {
            #expect(Self.honors(start + box("moov", track("vide", [.edits]) + movie) + shared + sound) == isHonored)
        }
        // 目录也可以在最后，分段的除外
        if !marks.contains(.mvex) { #expect(Self.honors(start + sound + box("moov", movie)) == isHonored) }
    }

    @Test func saysSoWhenItCannotTell() {
        let start = box("ftyp", Data(count: 12)), movie = box("moov", box("trak", media("soun")))
        // 裸的 AAC 没有地方写，前面带着歌曲信息的也一样
        #expect(Self.honors(Data([0xFF, 0xF1, 0x50, 0x80]) + Data(count: 500)) == false)
        #expect(Self.honors(Data("ID3".utf8) + Data(count: 500)) == false)
        #expect(Self.honors(start + movie) == false)
        // 目录没有、读不到、只有一半，或者里面没有声音
        #expect(Self.honors(start + box("mdat", Data(count: 5_000))) == nil)
        #expect(Mp4Header.honorsDelay { _, _ in nil } == nil)
        #expect(Self.honors((start + movie).dropLast()) == nil)
        #expect(Self.honors(start + box("moov", box("trak", media("vide")))) == nil)
        // 坏文件里写着离谱的长度不能崩，塞满空盒子的也不能一直读下去
        #expect(Self.honors(start + big(1, 4) + Data("free".utf8) + big(.max, 8) + Data(count: 100)) == nil)
        var reads = 0
        #expect(Mp4Header.honorsDelay { _, _ in reads += 1; return self.box("free", Data(count: 8)) } == nil)
        #expect(reads < 100)
    }

    /// 画面是第一轨，声音是第二轨
    private func number(_ kind: String) -> Data { big(kind == "vide" ? 1 : 2, 4) }
    private func header(_ kind: String) -> Data { box("tkhd", Data(count: 12) + number(kind) + Data(count: 68)) }
    private func piece(_ kind: String, _ group: Data) -> Data { box("traf", box("tfhd", Data(count: 4) + number(kind)) + group) }
    private func big(_ value: Int, _ bytes: Int) -> Data { withUnsafeBytes(of: Int64(value).bigEndian) { Data($0.suffix(bytes)) } }
    private func box(_ name: String, _ body: Data) -> Data { big(body.count + 8, 4) + Data(name.utf8) + body }
    private func media(_ kind: String, _ table: Data = Data()) -> Data {
        box("mdia", box("hdlr", Data(count: 8) + Data(kind.utf8) + Data(count: 13)) + box("minf", box("stbl", table)))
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

    /// 通话占着声音时拿不到
    @MainActor
    private final class Session { var isFree = true }

    private let listener = Listener()
    private let session = Session()
    private let scratch = Scratch()
    private let output: RoomOutput
    private let cache: StreamCache

    init() {
        cache = StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 20)
        output = RoomOutput(listener: listener, cache: cache, network: StreamNetwork(queue: cache.queue, isLocal: true), claimSession: { [session] in session.isFree }, onClosed: {})
        output.setGain(gain: 0)
    }

    private func load(seconds: Double, at positionMs: Int64, isAac: Bool = false) async throws -> String? {
        let type = isAac ? "aac" : "wav", url = scratch.folder.appending(path: "\(UUID().uuidString).\(type)")
        let format = AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 2)!
        let file = try AVAudioFile(forWriting: url, settings: isAac ? [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2]
            : [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 16])
        let silence = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(44_100 * seconds))!
        silence.frameLength = silence.frameCapacity
        try file.write(from: silence)
        // 收好尾，文件头里才有正确的长度
        file.close()
        let stream = ResolvedStream(
            url: url.path, headers: [:], mimeType: nil, fileExtension: type, contentLength: 0, bitrateKbps: 0, cacheKey: url.path, isLocalFile: true, isKept: false, isPreview: false,
            quality: nil, levelId: nil, levelName: nil, resolvedAtMs: 0, videoId: nil, videoPart: 0, replacement: nil, roomUrl: nil, isLive: false
        )
        let audio = try await RoomAudioFile.open(stream, cache: cache, network: StreamNetwork(queue: cache.queue))
        #expect(audio.mimeType == "audio/\(type)")
        #expect(audio.available(offset: 100) == audio.lengthBytes - 100)
        let sound = LanSound(mediaId: "test", mimeType: audio.mimeType, lengthBytes: audio.lengthBytes, url: "", token: "", file: audio)
        return await withCheckedContinuation { continuation in output.load(sound: sound, positionMs: positionMs) { continuation.resume(returning: $0) } }
    }

    /// 空表示好了，否则是原因
    private func cue(at positionMs: Int64) async -> String? {
        await withCheckedContinuation { continuation in output.cue(positionMs: positionMs) { continuation.resume(returning: $0) } }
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

    /// 系统从这种文件的开头多裁了 48 毫秒，房间说的位置要把它算回来
    @Test func countsWhatTheSystemCutByGuessing() async throws {
        #expect(try await load(seconds: 20, at: 5_000, isAac: true) == nil)
        #expect(abs(output.exactPositionMs() - 5_000) < 1)
        #expect(abs(Double(output.durationMs()) - 20_048) < 60)
        // 从头放时，被裁掉的那一段已经没有了，等它过去才出声，之后的进度照样对得上
        #expect(await cue(at: 0) == nil)
        #expect(abs(output.exactPositionMs() - 48) < 1)
        let began = ContinuousClock.now
        output.start(positionMs: 0, delayMs: 400)
        try await Task.sleep(for: .milliseconds(1_400))
        let passed = Double((ContinuousClock.now - began) / .milliseconds(1))
        #expect(output.isPlaying())
        #expect(abs(output.exactPositionMs() - (passed - 400)) < 30)
        output.close()
        #expect(listener.events.isEmpty)
    }

    @Test func movesWithoutLoadingAgainAndTellsWhenItEnds() async throws {
        #expect(try await load(seconds: 6, at: 0) == nil)
        #expect(await cue(at: 5_300) == nil)
        output.start(positionMs: 5_300, delayMs: 50)
        for _ in 0..<60 where listener.events.isEmpty { try await Task.sleep(for: .milliseconds(50)) }
        #expect(listener.events == ["ended"])
        output.close()
    }

    /// 通话中拿不到声音，要和歌坏了分开说；通话结束后手上这份接着能用
    @Test func aCallIsNotTakenForABrokenSound() async throws {
        #expect(try await load(seconds: 6, at: 0) == nil)
        session.isFree = false
        #expect(await cue(at: 3_000) == "AUDIO_SUSPENDED")
        session.isFree = true
        #expect(await cue(at: 3_000) == nil)
        #expect(abs(output.exactPositionMs() - 3_000) < 1)
        // 被拒绝以后，房间会让同一份再装一次，手上的接着用
        session.isFree = false
        #expect(try await load(seconds: 6, at: 2_000) == "AUDIO_SUSPENDED")
        session.isFree = true
        #expect(try await load(seconds: 6, at: 2_000) == nil)
        #expect(abs(output.exactPositionMs() - 2_000) < 1)
        // 换了别的声音，手上什么都没有，这时才是真的停不到那里
        output.clear()
        #expect(await cue(at: 3_000) == "LOCAL_TRANSFER")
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
