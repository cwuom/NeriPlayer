import AVFoundation
import Testing
@testable import NeriPlayer

/// B 站和 YouTube 给的都是分段的 MP4。要不用下完就能放，放出来的又和原来一模一样
@Suite(.serialized)
struct FragmentedAudioTests {
    private final class Token {}
    private let scratch = Scratch()

    /// 把样本里的几段首尾相接，再加上平台会给的那种目录。样本是 44.1 kHz 单声道，前五段各 13 帧，最后一段 5 帧
    /// `claimed` 是目录里说中间每段有几帧，第一段总是照实写。`lead` 是文件里写着开头空了多少个采样
    private func song(repeating times: Int = 1, wrongLast: Bool = false, claimed: Int = 13, lead: Int = 0) throws -> Data {
        let sample = try Data(contentsOf: #require(Bundle(for: Token.self).url(forResource: "fragments", withExtension: "m4a")))
        let bounds = [712, 1763, 2718, 3810, 4884, 5966, 6479], pieces = zip(bounds, bounds.dropFirst()).map { Data(sample[$0..<$1]) }
        let order = (0..<times).flatMap { _ in 0..<5 } + [5]
        func big(_ value: Int, _ bytes: Int) -> Data { withUnsafeBytes(of: UInt64(value).bigEndian) { Data($0.suffix(bytes)) } }
        var map = Data("sidx".utf8) + big(0, 4) + big(1, 4) + big(44_100, 4) + big(0, 8) + big(order.count, 4)
        for (row, piece) in order.enumerated() {
            let ticks = piece == 5 ? 5 * 1024 - 96 + (wrongLast ? 2048 : 0) : (row == 0 ? 13 : claimed) * 1024
            map += big(pieces[piece].count, 4) + big(ticks, 4) + big(0x9000_0000, 4)
        }
        map = big(map.count + 4, 4) + map
        var head = Data(sample[..<712])
        if lead > 0 {
            func box(_ name: String, _ body: Data) -> Data { big(body.count + 8, 4) + Data(name.utf8) + body }
            func size(_ at: Int) -> Int { head[at..<at + 4].reduce(0) { $0 << 8 | Int($1) } }
            let edits = box("edts", box("elst", big(0, 4) + big(1, 4) + big(0, 4) + big(lead, 4) + big(0x10000, 4)))
            let places = ["moov", "trak"].map { head.firstRange(of: Data($0.utf8))!.lowerBound - 4 }
            head.insert(contentsOf: edits, at: places[1] + size(places[1]))
            for place in places { head.replaceSubrange(place..<place + 4, with: big(size(place) + edits.count, 4)) }
        }
        var whole = head + map, time = 0
        for (row, index) in order.enumerated() {
            var piece = pieces[index]
            piece.replaceSubrange(20..<24, with: big(row + 1, 4))
            piece.replaceSubrange(48..<56, with: big(whole.count, 8))
            piece.replaceSubrange(80..<88, with: big(time, 8))
            whole += piece
            time += (index == 5 ? 5 : 13) * 1024
        }
        return whole
    }

    private func reading(_ data: Data) throws -> FragmentedAudio {
        guard case .ready(let audio) = FragmentedAudio.read(data, fileLength: Int64(data.count)) else { throw StreamError.damaged }
        return audio
    }

    /// 照着目录把整个文件摊开
    private func spread(_ audio: FragmentedAudio, _ data: Data) -> Data {
        var whole = audio.index
        for fragment in audio.fragments {
            let raw = Data(data[Int(fragment.offset)..<Int(fragment.end)])
            var found = Mp4Fragment()
            found.scan(upTo: raw.count, offset: fragment.offset) { Data(raw[$0..<$0 + $1]) }
            for frame in found.frames.prefix(fragment.frames) { whole += raw[frame] + Data(count: audio.frameBytes - frame.count) }
        }
        return whole
    }

    private func samples(_ data: Data, _ name: String) throws -> [Float] {
        let url = scratch.folder.appending(path: name)
        try data.write(to: url)
        let file = try AVAudioFile(forReading: url), buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: AVAudioFrameCount(file.length))!
        try file.read(into: buffer)
        return Array(UnsafeBufferPointer(start: buffer.floatChannelData![0], count: Int(buffer.frameLength)))
    }

    @Test func soundsExactlyLikeTheOriginal() throws {
        let original = try song(repeating: 4), audio = try reading(original), whole = spread(audio, original)
        #expect(audio.frameCount == 4 * 5 * 13 + 5)
        #expect(Int64(whole.count) == audio.length)
        let heard = try samples(whole, "indexed.m4a"), wanted = try samples(original, "original.m4a")
        #expect(wanted.count > 200_000)
        #expect(heard.count >= wanted.count)
        #expect(Array(heard.prefix(wanted.count)) == wanted)
    }

    /// 按播放进度从头听一遍，系统裁掉的都不在里面
    private func heard(_ url: URL) async throws -> [Float] {
        let asset = AVURLAsset(url: url), reader = try AVAssetReader(asset: asset)
        let output = AVAssetReaderAudioMixOutput(audioTracks: try await asset.loadTracks(withMediaType: .audio), audioSettings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVLinearPCMBitDepthKey: 32, AVLinearPCMIsFloatKey: true, AVLinearPCMIsBigEndianKey: false, AVLinearPCMIsNonInterleaved: false
        ])
        reader.add(output)
        reader.startReading()
        var result: [Float] = []
        while let next = output.copyNextSampleBuffer() { result += try next.dataBuffer!.dataBytes().withUnsafeBytes { Array($0.bindMemory(to: Float.self)) } }
        return result
    }

    /// 房主直接放整个文件，成员边下边放用的是重新编过的目录。系统在两边裁掉的要一样多，还回去的也一样多
    @Test func startsAtTheSameSoundEitherWay() async throws {
        var starts: [[Float]] = []
        for lead in [0, 1_024] {
            let original = try song(repeating: 4, lead: lead), audio = try reading(original)
            let direct = scratch.folder.appending(path: "direct-\(lead).m4a"), indexed = scratch.folder.appending(path: "indexed-\(lead).m4a")
            try original.write(to: direct)
            try spread(audio, original).write(to: indexed)
            #expect(Mp4Header.honorsDelay { Int($0) + $1 <= original.count ? original.subdata(in: Int($0)..<Int($0) + $1) : nil } == false)
            for url in [direct, indexed] {
                #expect(await GuessedTrim.length(in: AVURLAsset(url: url)) { false } == CMTime(value: 2_112, timescale: 44_100))
                starts.append(try await heard(url))
            }
        }
        // 重新编过的按整帧算，结尾会长一点点
        let common = 200_000
        #expect(starts.allSatisfy { $0.count > common })
        #expect(starts[0].prefix(common) == starts[1].prefix(common))
        #expect(starts[2].prefix(common) == starts[3].prefix(common))
        // 文件里写的那一段是另外再裁的，不包括在系统猜的里面
        #expect(starts[0].count - starts[2].count == 1_024)
    }

    /// 从房主那里边下边放时，也要知道系统是照文件裁的还是猜的
    @Test @MainActor func theLoaderKnowsWhatTheFileSays() async throws {
        let noted = scratch.folder.appending(path: "noted.m4a")
        let file = try AVAudioFile(forWriting: noted, settings: [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 1])
        let silence = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 441_000)!
        silence.frameLength = silence.frameCapacity
        try file.write(from: silence)
        file.close()
        for (body, trim) in [(try song(repeating: 20), 2_112.0), (try song(repeating: 20, lead: 1_024), 2_112), (try Data(contentsOf: noted), 0)] {
            let server = try await RangeServer(body, type: "audio/mp4", pace: nil)
            let cache = StreamCache(directory: scratch.folder.appending(path: "cache-\(UUID())"), limitBytes: 1 << 30)
            let loader = StreamLoader(source: StreamSource(key: "song", url: server.url, fileExtension: "m4a"), cache: cache, network: StreamNetwork(queue: cache.queue, isLocal: true))
            #expect(await GuessedTrim.length(in: loader.makeAsset()) { loader.honorsDelay }.seconds * 44_100 == trim)
        }
    }

    /// 开头给得不够时说清楚还要多少，不能乱猜
    @Test func asksForTheRestOfTheHead() throws {
        let data = try song(repeating: 300), length = Int64(data.count)
        var have = 0, rounds = 0
        while rounds < 20 {
            rounds += 1
            switch FragmentedAudio.read(data.prefix(have), fileLength: length) {
            case .needs(let end):
                #expect(end > Int64(have) && end <= length)
                have = Int(end)
                continue
            case .ready(let audio): #expect(audio.frameCount == 300 * 5 * 13 + 5)
            case .unsupported: Issue.record("被当成不认识的文件")
            }
            break
        }
        #expect(have > 712 + 1_500 * 12 && have < data.count / 4)
    }

    @Test func leavesOtherFilesAlone() throws {
        let sample = try song()
        func isRefused(_ data: Data) -> Bool { if case .unsupported = FragmentedAudio.read(data, fileLength: Int64(data.count)) { true } else { false } }
        func swapped(_ a: String, _ b: String) -> Data {
            var data = sample
            data.replaceSubrange(data.firstRange(of: Data(a.utf8))!, with: Data(b.utf8))
            return data
        }
        #expect(isRefused(swapped("sidx", "free")))
        #expect(isRefused(swapped("mp4a", "fLaC")))
        #expect(isRefused(swapped("mp4a", "enca")))
        #expect(isRefused(swapped("soun", "vide")))
        #expect(isRefused(Data("fLaC".utf8) + sample))
        #expect(isRefused(Data(repeating: 0xFF, count: 200_000)))
        // 坏文件可以认不出，但不能崩
        for length in stride(from: 0, to: 2_000, by: 7) { _ = FragmentedAudio.read(sample.prefix(length), fileLength: Int64(length)) }
        var random = SystemRandomNumberGenerator()
        for _ in 0..<3_000 {
            var broken = sample
            for _ in 0..<3 { broken[Int.random(in: 0..<1_400, using: &random)] = .random(in: 0...255, using: &random) }
            if case .ready(let audio) = FragmentedAudio.read(broken, fileLength: Int64(broken.count)) { #expect(audio.fragments.last!.end <= Int64(broken.count)) }
        }
    }

    /// 大到离谱的长度，乘起来、加起来都不能溢出
    @Test func absurdNumbersAreNotTrusted() throws {
        let sample = try song()
        for bytes in [[UInt8](repeating: 0xFF, count: 4), [0x7F, 0xFF, 0xFF, 0xFF], [UInt8](repeating: 0xFF, count: 8), [0x7F] + [UInt8](repeating: 0xFF, count: 7)] {
            for at in 0..<1_400 {
                var broken = sample
                broken.replaceSubrange(at..<at + bytes.count, with: bytes)
                guard case .ready(let audio) = FragmentedAudio.read(broken, fileLength: Int64(broken.count)) else { continue }
                #expect(audio.fragments.last!.end <= Int64(broken.count))
                _ = audio.index.count
            }
        }
    }

    @Test func aVeryLongOneUsesWideNumbers() throws {
        let audio = try reading(song(repeating: 1_000, claimed: 1_200))
        #expect(audio.length > 1 << 32)
        #expect(audio.index.firstRange(of: Data("co64".utf8)) != nil)
        #expect(audio.fragment(holding: 12) == 0 && audio.fragment(holding: 13) == 1 && audio.fragment(holding: 13 + 1_200 * 1000 - 1) == 1000 && audio.fragment(holding: 13 + 1_200 * 1000) == 1001)
        #expect(audio.fileEnd(for: audio.length) == audio.fragments.last!.end)
        #expect(audio.fileEnd(for: Int64(audio.index.count) + 1) == audio.fragments[0].end)
    }

    @MainActor
    private func play(_ body: Data, pace: Int?, from start: Double = 0) async throws -> (server: RangeServer, cache: StreamCache, player: AVPlayer, waited: Duration) {
        let server = try await RangeServer(body, type: "audio/mp4", pace: pace)
        let cache = StreamCache(directory: scratch.folder.appending(path: "cache-\(UUID())"), limitBytes: 1 << 30)
        let loader = StreamLoader(source: StreamSource(key: "song", url: server.url, fileExtension: "m4a"), cache: cache, network: StreamNetwork(queue: cache.queue, isLocal: true))
        let player = AVPlayer(playerItem: AVPlayerItem(asset: loader.makeAsset())), clock = ContinuousClock(), began = clock.now
        player.isMuted = true
        if start > 0 { await player.seek(to: CMTime(seconds: start, preferredTimescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero) }
        player.play()
        for _ in 0..<800 where player.currentTime().seconds < start + 0.3 { try await Task.sleep(for: .milliseconds(25)) }
        #expect(player.currentTime().seconds >= start + 0.3)
        return (server, cache, player, clock.now - began)
    }

    /// 七分多钟、一千五百段，网速每秒 400 KB。以前要先下完才出声，要二十多秒
    @Test @MainActor func startsBeforeTheRestArrives() async throws {
        let body = try song(repeating: 300)
        let (server, _, player, waited) = try await play(body, pace: 400_000)
        #expect(waited < .seconds(8))
        #expect(server.sent.withLock { $0 } < body.count / 2)
        #expect(abs(player.currentItem!.duration.seconds - Double(300 * 5 * 13 + 5) * 1024 / 44_100) < 0.2)
        player.replaceCurrentItem(with: nil)
    }

    @Test @MainActor func jumpsWithoutTheMiddle() async throws {
        let body = try song(repeating: 300)
        let (server, _, player, _) = try await play(body, pace: 400_000, from: 400)
        #expect(server.sent.withLock { $0 } < body.count / 2)
        player.replaceCurrentItem(with: nil)
    }

    /// 存下来的仍是平台给的原样，下次能直接打开
    @Test @MainActor func keepsTheOriginalInTheCache() async throws {
        let body = try song(repeating: 20)
        let (_, cache, player, _) = try await play(body, pace: nil)
        for _ in 0..<100 where cache.completeFile(key: "song") == nil { try await Task.sleep(for: .milliseconds(50)) }
        let stored = try Data(contentsOf: #require(cache.completeFile(key: "song")))
        #expect(stored == body)
        player.replaceCurrentItem(with: nil)
    }

    /// 最后一帧说自己伸到了文件外面。要当成坏文件停下来，不能一直读下去
    @Test @MainActor func aLastFrameBeyondTheFileEndsInAnError() async throws {
        var body = try song(repeating: 4)
        let run = try #require(body.range(of: Data("trun".utf8), options: .backwards)).lowerBound - 4
        let end = run + body[run..<run + 4].reduce(0) { $0 << 8 | Int($1) }
        // 每帧最后写的是有多大。这一帧只有 77 字节
        body.replaceSubrange(end - 4..<end, with: [0, 0, 2, 0])
        let server = try await RangeServer(body, type: "audio/mp4", pace: nil)
        let cache = StreamCache(directory: scratch.folder.appending(path: "cache-\(UUID())"), limitBytes: 1 << 30)
        let loader = StreamLoader(source: StreamSource(key: "song", url: server.url, fileExtension: "m4a"), cache: cache, network: StreamNetwork(queue: cache.queue, isLocal: true))
        let player = AVPlayer(playerItem: AVPlayerItem(asset: loader.makeAsset()))
        player.isMuted = true
        await player.seek(to: CMTime(seconds: 5.8, preferredTimescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero)
        player.play()
        // 播放器自己不说，看门狗看的是这两样
        for _ in 0..<400 where !loader.supply.isAbandoned { try await Task.sleep(for: .milliseconds(25)) }
        #expect(loader.supply.isAbandoned && loader.failureReason == StreamError.damaged.description)
        player.replaceCurrentItem(with: nil)
    }

    /// 目录说最后一段有七帧，其实只有五帧，也要能放到头
    @Test @MainActor func survivesAMapThatPromisesTooMuch() async throws {
        let (_, _, player, _) = try await play(song(repeating: 4, wrongLast: true), pace: nil)
        await player.seek(to: CMTime(seconds: 5.8, preferredTimescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero)
        for _ in 0..<120 where player.currentTime().seconds < 6.1 { try await Task.sleep(for: .milliseconds(25)) }
        #expect(player.currentTime().seconds >= 6.1)
        #expect(player.currentItem?.error == nil)
        player.replaceCurrentItem(with: nil)
    }
}
