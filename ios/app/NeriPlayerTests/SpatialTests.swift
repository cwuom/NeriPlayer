import AVFoundation
import Testing
@testable import NeriPlayer

/// 立体声铺成六声道放：摆法怎么算、怎么放、和音效一起开着时对不对
struct SpatialTests {
    private nonisolated static let rate = 44_100, seconds = 8, frames = rate * seconds
    private static let block = 1_024
    /// 铺开以后整体低 2 dB，给耳机渲染留余地
    private static let headroom: Float = 0.794

    /// 人声在正中，一把吉他偏左，镲片两边相反
    private nonisolated static func vocal(_ frame: Int) -> Float {
        let time = Double(frame) / Double(rate), isSinging = time.truncatingRemainder(dividingBy: 2) < 1.4
        let phase = 2 * .pi * 220 * time + 1.5 * sin(2 * .pi * 5 * time)
        return isSinging ? Float(0.16 * sin(phase) + 0.1 * sin(2 * phase) + 0.07 * sin(5 * phase)) : 0
    }

    private nonisolated static func music(_ frame: Int, _ channel: Int) -> Float {
        let time = Double(frame) / Double(rate), beat = time.truncatingRemainder(dividingBy: 0.5)
        let guitar = 0.18 * exp(-3 * beat) * sin(2 * .pi * 523 * time) * (channel == 0 ? 1 : 0.25)
        let cymbal = 0.05 * exp(-9 * beat) * sin(2 * .pi * 8_100 * time) * (channel == 0 ? 1 : -1)
        let kick = 0.3 * exp(-12 * beat) * sin(2 * .pi * 55 * time)
        return Float(guitar + cymbal + kick)
    }

    private nonisolated static func mix(_ frame: Int, _ channel: Int) -> Float { vocal(frame) + music(frame, channel) }

    private static let map: Data = {
        let core = neri_spatial_analysis_create(Double(rate))!
        defer { neri_spatial_analysis_destroy(core) }
        let song = (0..<frames).flatMap { [mix($0, 0), mix($0, 1)] }, vocals = (0..<frames).flatMap { [vocal($0), vocal($0)] }
        neri_spatial_analysis_push(core, song, vocals, Int32(frames))
        var keeps = false
        let count = neri_spatial_analysis_finish(core, &keeps)
        return Data(bytes: neri_spatial_analysis_data(core), count: Int(count))
    }()

    private func song(in folder: URL) throws -> URL {
        let url = folder.appending(path: "song.wav")
        let format = try #require(AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: Double(Self.rate), channels: 2, interleaved: false))
        let file = try AVAudioFile(forWriting: url, settings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: Self.rate, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 32, AVLinearPCMIsFloatKey: true
        ])
        let buffer = try #require(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(Self.frames)))
        buffer.frameLength = buffer.frameCapacity
        for channel in 0..<2 { for frame in 0..<Self.frames { buffer.floatChannelData![channel][frame] = Self.mix(frame, channel) } }
        try file.write(from: buffer)
        return url
    }

    /// 像播放时那样一块一块地放，返回放出来的各个声道
    private func play(_ values: SoundTarget.Values = .init(), spreads: Bool, isAllowed: Bool = true, from first: Int = 0, count: Int = frames) throws -> [[Float]] {
        let scratch = Scratch(), target = SoundTarget(), feed = VocalFeed(target: VocalTarget())
        defer { withExtendedLifetime(scratch) {} }
        target.set(values)
        feed.watch()
        var stage: SpatialStage?
        if spreads {
            let made = SpatialStage(map: Self.map, source: .file(try song(in: scratch.folder)), rate: Self.rate, seconds: Double(Self.seconds), feed: feed) { Issue.record("gave up") }
            stage = try #require(made)
        }
        stage?.set(isAllowed: isAllowed)
        let processor = SoundProcessor(target: target, origin: .other, shiftsPitch: false, spreads: spreads)
        processor.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block, prior: .init())
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block)
        feed.pin(Int64(first * 1000 / Self.rate))
        stage?.wake()
        stage?.settle()
        let channels = spreads ? 6 : 2
        var out = [[Float]](repeating: [], count: channels)
        let memory = UnsafeMutablePointer<Float>.allocate(capacity: channels * Self.block)
        defer { memory.deallocate() }
        let pointers = (0..<channels).map { memory + $0 * Self.block }
        for start in stride(from: first, to: first + count - Self.block, by: Self.block) {
            memory.update(repeating: 0, count: channels * Self.block)
            for channel in 0..<2 { for index in 0..<Self.block { pointers[channel][index] = Self.mix(start + index, channel) } }
            let time = CMTimeRange(start: CMTime(value: Int64(start), timescale: Int32(Self.rate)), duration: CMTime(value: Int64(Self.block), timescale: Int32(Self.rate)))
            let frame = try #require(feed.process(channels: pointers, count: 2, stride: 1, frames: Self.block, time: time))
            processor.process(channels: pointers, count: 2, stride: 1, frames: Self.block, spreading: stage, at: frame)
            for channel in 0..<channels { out[channel].append(contentsOf: UnsafeBufferPointer(start: pointers[channel], count: Self.block)) }
            // 后台平时有好几秒的时间，这里放得比实际快得多，要停下来等它
            if (start - first) / Self.block % 16 == 15 {
                stage?.wake()
                stage?.settle()
            }
        }
        return out
    }

    /// 六个声道合回两个，和 `wanted` 差多少分贝
    private func difference(_ six: [[Float]], _ wanted: [[Float]], skipping: Int = 8_192) -> Double {
        var noise = 0.0, power = 0.0
        for channel in 0..<2 {
            for index in skipping..<min(six[0].count, wanted[0].count) - skipping {
                let sum = six[channel][index] + 0.70710678 * (six[2][index] + six[4 + channel][index]), ideal = Self.headroom * wanted[channel][index]
                noise += Double((sum - ideal) * (sum - ideal))
                power += Double(ideal * ideal)
            }
        }
        return 10 * log10(max(noise, 1e-12) / power)
    }

    private func level(_ samples: some Collection<Float>) -> Double { 10 * log10(samples.reduce(1e-12) { $0 + Double($1 * $1) } / Double(samples.count)) }

    private func effects(_ change: (inout [Float]) -> Void) -> SoundTarget.Values {
        var values = SoundTarget.Values()
        // 下标见核心里的 neri_dsp_params.h：总开关、限幅、限幅上限和释放、声场宽度
        for (index, value) in [(0, Float(1)), (1, 1), (4, 1), (5, -1), (6, 80), (81, 1)] { values.params[index] = value }
        change(&values.params)
        values.usesEffects = true
        return values
    }

    @Test func voiceGoesToTheMiddleAndTheRestStaysAround() throws {
        let six = try play(spreads: true)
        // 1.4 到 2 秒之间没有人唱
        let singing = 20_000..<55_000, quiet = 66_000..<86_000
        #expect(level(six[2][singing]) > level(six[2][quiet]) + 6)
        #expect(level(six[4]) > -70 && level(six[5]) > -70)
        #expect(six[3].allSatisfy { $0 == 0 })
        // 音色按耳边听到的来补，六个声道直接加起来不会和原来的波形一模一样，但要还是那首歌、差不多响
        let plain = try play(spreads: false), apart = difference(six, plain)
        #expect(apart < -10, "六个声道加起来差了 \(apart) dB")
        let whole = six[0].indices.map { six[0][$0] + 0.70710678 * (six[2][$0] + six[4][$0]) }
        let louder = level(whole) - level(plain[0]) - 20 * log10(Double(Self.headroom))
        #expect(abs(louder) < 2, "响了 \(louder) dB")
    }

    /// 应用里的音效开着时，铺开的声音也要是同样的音效
    @Test func soundEffectsApplyToEveryDirection() throws {
        let plain = difference(try play(spreads: true), try play(spreads: false))
        let equalizer = effects { params in
            params[8] = 1
            for (band, gain) in [6, 5, 2, 0, -3, -4, 0, 3, 5, 6].enumerated() { params[9 + band] = Float(gain) }
        }
        let everything = effects { params in
            for (index, value) in [(2, Float(3)), (70, 8), (71, 100), (72, 5), (73, 8_000), (79, 0.5), (81, 1.3), (87, 0.3), (88, 0.5), (89, 0.5)] { params[index] = value }
            // 压缩器
            for (index, value) in [(91, Float(1)), (92, -24), (93, 5), (94, 10), (95, 150), (96, 6), (97, 6)] { params[index] = value }
        }
        for values in [equalizer, everything] {
            let with = difference(try play(values, spreads: true), try play(values, spreads: false))
            #expect(with < plain + 4, "没开音效时差 \(plain) dB，开着时差 \(with) dB")
        }
    }

    @Test func balanceMovesTheMiddleToo() throws {
        var values = SoundTarget.Values()
        values.balance = -1
        let six = try play(values, spreads: true)
        #expect(six[1].allSatisfy { $0 == 0 } && six[2].allSatisfy { $0 == 0 } && six[5].allSatisfy { $0 == 0 })
        #expect(level(six[0]) > -40)
    }

    /// 不能铺开时放原来的声音，六个声道的总响度不变
    @Test func theOriginalPlaysWhenItCannotBeSpread() throws {
        let six = try play(spreads: true, isAllowed: false, count: 3 * Self.rate)
        #expect((2..<6).allSatisfy { channel in six[channel].allSatisfy { $0 == 0 } })
        #expect(six[0].indices.allSatisfy { abs(six[0][$0] - Self.headroom * Self.mix($0, 0)) < 1e-3 })
    }

    @Test func aSongStartedInTheMiddleSoundsTheSame() throws {
        let first = 3 * Self.rate, whole = try play(spreads: true), part = try play(spreads: true, from: first, count: 2 * Self.rate)
        let offset = first / Self.block * Self.block, shift = first - offset
        for channel in [0, 1, 2, 4, 5] {
            let gap = (20_000..<60_000).map { abs(part[channel][$0] - whole[channel][offset + shift + $0]) }.max() ?? 1
            #expect(gap < 0.02, "声道 \(channel) 差 \(gap)")
        }
    }

    /// 放过一阵再往回跳：早先备好的已经被盖掉，要从跳到的地方重新备
    @Test func jumpingBackPreparesThatPlaceAgain() throws {
        let scratch = Scratch(), feed = VocalFeed(target: VocalTarget())
        defer { withExtendedLifetime(scratch) {} }
        let made = SpatialStage(map: Self.map, source: .file(try song(in: scratch.folder)), rate: Self.rate, seconds: Double(Self.seconds), feed: feed) { Issue.record("gave up") }
        let stage = try #require(made)
        feed.watch()
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block)
        for second in 0...5 {
            feed.pin(Int64(second * 1000))
            stage.wake()
            stage.settle()
        }
        feed.pin(500)
        stage.wake()
        let prepared = stage.settle()
        #expect(prepared > 0.8 && prepared < 3.1, "备好了 \(prepared) 秒")
    }

    @Test func aMapOfAnotherSongIsRefused() throws {
        let feed = VocalFeed(target: VocalTarget()), source = SongSource.file(URL(filePath: "/nowhere.wav"))
        #expect(SpatialStage(map: Self.map, source: source, rate: Self.rate, seconds: 60, feed: feed, onUnfit: {}) == nil)
        #expect(SpatialStage(map: Self.map.prefix(40), source: source, rate: Self.rate, seconds: 8, feed: feed, onUnfit: {}) == nil)
        #expect(SpatialStage(map: Self.map, source: source, rate: 192_000, seconds: 8, feed: feed, onUnfit: {}) == nil)
    }

    /// 真的用系统播放器放，全程静音：接上六声道的处理环节，换地方以后重新备好，关掉开关再拆下来
    @MainActor @Test func theSystemPlayerTakesSixChannels() async throws {
        guard #available(iOS 27, *) else { return }
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        try store.write("song", .map(Self.map))
        let engine = QueueEngine(cache: StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 20))
        engine.setMutedForTesting()
        engine.apply(placements: store)
        engine.load(EngineTrack(token: 1, songKey: "song", recording: "song", location: .file(try song(in: scratch.folder))), startMs: 0, autoplay: true)
        try await wait("接上空间音频") { engine.stageForTesting != nil }
        try await wait("放起来") { engine.positionMs > 900 }
        let stage = try #require(engine.stageForTesting)
        #expect(stage.settle() > 0.8)
        engine.seek(5_000)
        try await wait("跳过去") { engine.positionMs > 5_300 }
        #expect(stage.settle() > 0.8)
        engine.apply(placements: nil)
        try await wait("拆下来") { engine.stageForTesting == nil }
        try await wait("接着放") { engine.positionMs > 6_300 }
    }

    @MainActor private func wait(_ what: Comment, until condition: () -> Bool) async throws {
        for _ in 0..<800 where !condition() { try await Task.sleep(for: .milliseconds(10)) }
        #expect(condition(), what)
    }

    // MARK: 存起来的摆法

    @Test func placementsAreKeptAndTheOldestGoFirst() throws {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        let store = SpatialStore(folder: scratch.folder.appending(path: "maps"), limit: 1_000)
        #expect(store.read("a") == nil && !store.contains("a") && store.hasRoom)
        try store.write("a", .map(Data(count: 400)))
        try store.write("b", .keepsOriginal)
        #expect(store.read("a") == .map(Data(count: 400)) && store.read("b") == .keepsOriginal && store.contains("b"))
        try store.write("c", .map(Data(count: 550)))
        #expect(!store.hasRoom)
        // a 刚听过，最久没用的是 c
        for (name, age) in [("a", 10.0), ("b", 30), ("c", 20)] {
            try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSinceNow: -age)], ofItemAtPath: store.file(name).path)
        }
        try store.write("d", .map(Data(count: 200)))
        #expect(store.contains("a") && store.contains("d") && !store.contains("c"))
        store.forget("a")
        #expect(store.read("a") == nil)
    }
}
