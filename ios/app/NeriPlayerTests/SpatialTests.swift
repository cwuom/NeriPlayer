import AVFoundation
import Synchronization
import Testing
@testable import NeriPlayer

/// 立体声铺到四周放：摆法怎么算、怎么放、和音效一起开着时对不对
struct SpatialTests {
    nonisolated static let rate = 44_100, seconds = 8, frames = rate * seconds
    private static let block = 1_024

    /// 人声在正中，一把吉他偏左，镲片两边相反
    nonisolated static func vocal(_ frame: Int) -> Float {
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

    nonisolated static func mix(_ frame: Int, _ channel: Int) -> Float { vocal(frame) + music(frame, channel) }

    static let map = map(frames: frames)
    /// 核心仓库里的那份，和发布页上的一样。测试不联网
    nonisolated static let network = URL(filePath: #filePath).deletingLastPathComponent().appending(path: "../../../np-submodule/NeriPlayer-Core/spatial/assets/spatial/shares.bin").standardizedFileURL

    static func map(frames: Int, of mix: (Int, Int) -> Float = mix) -> Data {
        let network = try! Data(contentsOf: network)
        let core = network.withUnsafeBytes { neri_spatial_analysis_create(Double(rate), $0.bindMemory(to: UInt8.self).baseAddress!, Int32($0.count), 2) }!
        defer { neri_spatial_analysis_destroy(core) }
        #expect(neri_spatial_analysis_push(core, (0..<frames).flatMap { [mix($0, 0), mix($0, 1)] }, Int32(frames)))
        let count = neri_spatial_analysis_finish(core, { true })
        return Data(bytes: neri_spatial_analysis_data(core), count: Int(count))
    }

    static func song(in folder: URL, isFlac: Bool = false, rate: Int = Self.rate, frames: Int = Self.frames) throws -> URL {
        let url = folder.appending(path: isFlac ? "song.flac" : "song.wav")
        let format = try #require(AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: Double(rate), channels: 2, interleaved: false))
        let file = try AVAudioFile(forWriting: url, settings: isFlac ? [AVFormatIDKey: kAudioFormatFLAC, AVSampleRateKey: rate, AVNumberOfChannelsKey: 2] : [
            AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: rate, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 32, AVLinearPCMIsFloatKey: true
        ])
        let buffer = try #require(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(frames)))
        buffer.frameLength = buffer.frameCapacity
        for channel in 0..<2 { for frame in 0..<frames { buffer.floatChannelData![channel][frame] = mix(frame, channel) } }
        try file.write(from: buffer)
        return url
    }

    /// 一份摆法，放到一半才给也行
    private nonisolated final class Held: Sendable {
        let map: Mutex<Data?>
        init(_ map: Data?) { self.map = .init(map) }
    }

    private func stage(_ file: URL, _ held: Held = Held(Self.map), _ taste: SpatialTaste = .init(), feed: VocalFeed) throws -> SpatialStage {
        let knobs = SpatialKnobs()
        knobs.set(taste)
        return try #require(SpatialStage(source: .file(file), rate: Self.rate, seconds: Double(Self.seconds), feed: feed, knobs: knobs, placement: { held.map.withLock { $0 } }) { Issue.record("gave up") })
    }

    /// 像播放时那样一块一块地放，返回两只耳朵听到的。`input` 是空的就放上面那首歌
    private func play(_ values: SoundTarget.Values = .init(), spreads: Bool, isAllowed: Bool = true, turnsOffHalfway: Bool = false, map: Data? = Self.map, lateMap: Data? = nil, taste: SpatialTaste = .init(), from first: Int = 0, count: Int = frames, input: [[Float]]? = nil) throws -> [[Float]] {
        let scratch = Scratch(), target = SoundTarget(), feed = VocalFeed(target: VocalTarget())
        defer { withExtendedLifetime(scratch) {} }
        target.set(values)
        feed.watch()
        let held = Held(map), stage = spreads ? try stage(try Self.song(in: scratch.folder), held, taste, feed: feed) : nil
        stage?.set(isAllowed: isAllowed)
        let processor = SoundProcessor(target: target, origin: .other, shiftsPitch: false)
        processor.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block, prior: .init())
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block)
        feed.pin(Int64(first * 1000 / Self.rate))
        stage?.wake()
        stage?.settle()
        guard turnsOffHalfway || lateMap != nil else { return try roll(feed, processor, stage, from: first, count: count, input: input) }
        // 摆法早一点给，已经备好的几秒放完以后还要看一会儿
        let half = count / (lateMap == nil ? 2 : 8) / Self.block * Self.block
        let begin = try roll(feed, processor, stage, from: first, count: half + Self.block, input: input)
        if turnsOffHalfway { stage?.set(isAllowed: false) }
        if let lateMap {
            held.map.withLock { $0 = lateMap }
            stage?.place()
        }
        let rest = try roll(feed, processor, stage, from: first + half, count: count - half, input: input)
        return zip(begin, rest).map { $0 + $1 }
    }

    /// 从 `first` 起一块一块地放。`isWatched` 为假时后台一次都不来
    private func roll(_ feed: VocalFeed, _ processor: SoundProcessor, _ stage: SpatialStage?, from first: Int, count: Int, input: [[Float]]? = nil, isWatched: Bool = true) throws -> [[Float]] {
        let channels = 2
        var out = [[Float]](repeating: [], count: channels)
        let memory = UnsafeMutablePointer<Float>.allocate(capacity: channels * Self.block)
        defer { memory.deallocate() }
        let pointers = (0..<channels).map { memory + $0 * Self.block }
        for start in stride(from: first, to: first + count - Self.block, by: Self.block) {
            memory.update(repeating: 0, count: channels * Self.block)
            for channel in 0..<2 { for index in 0..<Self.block { pointers[channel][index] = input?[channel][start + index] ?? Self.mix(start + index, channel) } }
            let time = CMTimeRange(start: CMTime(value: Int64(start), timescale: Int32(Self.rate)), duration: CMTime(value: Int64(Self.block), timescale: Int32(Self.rate)))
            let frame = try #require(feed.process(channels: pointers, count: 2, stride: 1, frames: Self.block, time: time))
            processor.process(channels: pointers, count: 2, stride: 1, frames: Self.block, spreading: stage, at: frame)
            for channel in 0..<channels { out[channel].append(contentsOf: UnsafeBufferPointer(start: pointers[channel], count: Self.block)) }
            // 后台平时有好几秒的时间，这里放得比实际快得多，要停下来等它
            if isWatched, (start - first) / Self.block % 16 == 15 {
                stage?.wake()
                stage?.settle()
            }
        }
        return out
    }

    /// 两份声音差多少分贝，头尾不算
    private func difference(_ one: [[Float]], _ other: [[Float]], skipping: Int = 8_192) -> Double {
        var noise = 0.0, power = 0.0
        for channel in 0..<2 {
            for index in skipping..<min(one[0].count, other[0].count) - skipping {
                noise += pow(Double(one[channel][index] - other[channel][index]), 2)
                power += pow(Double(other[channel][index]), 2)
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
        // 铺开和不铺开用同一份，只比处理的先后
        values.spreadParams = values.params
        (values.usesEffects, values.usesEffectsWhenSpread) = (true, true)
        return values
    }

    /// 铺开以后要听得出不一样，但还是那首歌、差不多响
    @Test func spreadingChangesTheSpaceNotTheLoudness() throws {
        let ears = try play(spreads: true), plain = try play(spreads: false)
        #expect(difference(ears, plain) > -12)
        // 吉他偏左，放到左前方以后右耳也会多听到一点，所以看两只耳朵加起来
        func louder(_ ears: [[Float]]) -> Double { level(ears.joined().map(\.self)) - level(plain.joined().map(\.self)) }
        let balanced = louder(ears), raw = louder(try play(spreads: true, taste: SpatialTaste(calibrates: false)))
        #expect(abs(raw) < 2 && abs(balanced) < 2, "响了 \(balanced) dB，不校准时 \(raw) dB")
        #expect(ears.joined().allSatisfy { abs($0) < 1 })
    }

    /// 应用里的音效开着时，铺开的声音也要是同样的音效
    @Test func soundEffectsApplyToTheSpreadSong() throws {
        let ears = try play(spreads: true)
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
            let together = try play(values, spreads: true)
            #expect(difference(together, ears) > -20, "音效没有起作用")
            let after = try play(values, spreads: false, count: ears[0].count, input: ears), apart = difference(together, after)
            #expect(apart < -40, "和先铺开再加音效差 \(apart) dB")
        }
    }

    @Test func balanceSilencesOneEar() throws {
        var values = SoundTarget.Values()
        values.balance = -1
        let ears = try play(values, spreads: true)
        #expect(ears[1].allSatisfy { $0 == 0 })
        #expect(level(ears[0]) > -40)
    }

    /// 不能铺开时原样放，不改响度
    @Test func theOriginalPlaysWhenItCannotBeSpread() throws {
        let ears = try play(spreads: true, isAllowed: false, count: 3 * Self.rate)
        for channel in 0..<2 { #expect(ears[channel].indices.allSatisfy { abs(ears[channel][$0] - Self.mix($0, channel)) < 1e-3 }) }
    }

    @Test func aSongStartedInTheMiddleSoundsTheSame() throws {
        let first = 3 * Self.rate, whole = try play(spreads: true), part = try play(spreads: true, from: first, count: 2 * Self.rate)
        let offset = first / Self.block * Self.block, shift = first - offset
        for channel in 0..<2 {
            let gap = (20_000..<60_000).map { abs(part[channel][$0] - whole[channel][offset + shift + $0]) }.max() ?? 1
            #expect(gap < 0.02, "第 \(channel) 只耳朵差 \(gap)")
        }
    }

    /// 放过一阵再往回跳：早先备好的已经被盖掉，要从跳到的地方重新备
    @Test func jumpingBackPreparesThatPlaceAgain() throws {
        let scratch = Scratch(), feed = VocalFeed(target: VocalTarget())
        defer { withExtendedLifetime(scratch) {} }
        let stage = try stage(try Self.song(in: scratch.folder), feed: feed)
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

    /// FLAC 跳转以后说的位置可能不准：声音比后台先到时，放原来的，核对过了再铺开。真的跳走以前照样铺开
    @Test func aJumpPlaysTheOriginalUntilThePositionIsChecked() throws {
        let scratch = Scratch(), feed = VocalFeed(target: VocalTarget())
        defer { withExtendedLifetime(scratch) {} }
        let stage = try stage(try Self.song(in: scratch.folder, isFlac: true), feed: feed), processor = SoundProcessor(target: SoundTarget(), origin: .other, shiftsPitch: false)
        processor.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block, prior: .init())
        feed.watch()
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block)
        /// 和原来的声音差多少分贝
        func change(from block: Int, count: Int, isWatched: Bool) throws -> Double {
            let first = block * Self.block, ears = try roll(feed, processor, stage, from: first, count: count * Self.block, isWatched: isWatched)
            let plain = (0..<2).map { channel in ears[channel].indices.map { Self.mix(first + $0, channel) } }
            return difference(ears, plain, skipping: 8 * Self.block)
        }
        feed.pin(0)
        stage.wake()
        stage.settle()
        #expect(try change(from: 0, count: 65, isWatched: true) > -12)
        // 往后跳一点，那里早就备好了
        feed.pin(Int64(86 * Self.block * 1000 / Self.rate))
        #expect(try change(from: 64, count: 20, isWatched: false) > -12)
        let jumped = try change(from: 86, count: 20, isWatched: false)
        #expect(jumped < -50, "没核对就铺开了，差 \(jumped) dB")
        stage.wake()
        stage.settle()
        #expect(try change(from: 105, count: 33, isWatched: true) > -12)
    }

    /// 短歌一开始就备到了结尾，这时才发现播放器和解码差一截，照样要重新备
    @Test func aShiftFoundAfterTheEndIsPrepared() throws {
        let scratch = Scratch(), feed = VocalFeed(target: VocalTarget()), shift = 1_500, first = 6 * Self.rate
        defer { withExtendedLifetime(scratch) {} }
        let stage = try stage(try Self.song(in: scratch.folder), feed: feed)
        feed.watch()
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block)
        feed.pin(6_000)
        stage.wake()
        #expect(abs(stage.settle() - 2) < 0.2, "应该已经备到结尾")
        let memory = UnsafeMutablePointer<Float>.allocate(capacity: 2 * Self.block)
        defer { memory.deallocate() }
        let pointers = [memory, memory + Self.block]
        for start in stride(from: first, to: first + 16 * Self.block, by: Self.block) {
            for channel in 0..<2 { for index in 0..<Self.block { pointers[channel][index] = Self.mix(start + shift + index, channel) } }
            let time = CMTimeRange(start: CMTime(value: Int64(start), timescale: Int32(Self.rate)), duration: CMTime(value: Int64(Self.block), timescale: Int32(Self.rate)))
            _ = feed.process(channels: pointers, count: 2, stride: 1, frames: Self.block, time: time)
        }
        #expect(stage.endForTesting >= Int64(Self.frames))
        stage.wake()
        stage.settle()
        // 播放器快了这么多，结尾就早这么多，凑满最后一块
        let end = Int64(Self.frames - shift)
        #expect((end..<end + 2_048).contains(stage.endForTesting), "\(stage.endForTesting)")
    }

    @Test func aMapOfAnotherSongIsRefused() {
        #expect(SpatialFacts.usable(Self.map, for: 8.5) == Self.map && SpatialFacts.usable(Self.map, for: 60) == nil)
        #expect(SpatialFacts.usable(Self.map.prefix(40), for: 8) == nil && SpatialFacts.usable(Data(), for: 8) == nil && SpatialFacts.usable(nil, for: 8) == nil)
        let source = SongSource.file(URL(filePath: "/nowhere.wav"))
        #expect(SpatialStage(source: source, rate: 192_000, seconds: 8, feed: VocalFeed(target: VocalTarget()), knobs: SpatialKnobs(), placement: { nil }, onUnfit: {}) == nil)
    }

    /// 左右正好相反的歌已经宽到头了，再拆只会变糟。自动时原样铺开
    @Test func aWideSongIsPlain() throws {
        let facts = try #require(SpatialFacts(Self.map)), wide = try #require(SpatialFacts(Self.map(frames: Self.frames / 2) { Self.music($0, 0) * ($1 == 0 ? 1 : -1) }))
        #expect(!facts.isPlain && abs(facts.seconds - Double(Self.seconds)) < 0.1)
        #expect(wide.isPlain && abs(wide.seconds - Double(Self.seconds) / 2) < 0.1)
    }

    /// 应用自己渲染时才有房间感，能关掉，也能加重
    @Test func theRoomCanBeTurnedDown() throws {
        let usual = try play(spreads: true), dry = try play(spreads: true, taste: SpatialTaste(room: 0)), wet = try play(spreads: true, taste: SpatialTaste(room: 2))
        #expect((-40 ..< -5).contains(difference(dry, usual)) && (-40 ..< -5).contains(difference(wet, usual)))
    }

    /// 头大一点小一点，两侧的声音就差一点，还是一样响
    @Test func theHeadCanBeBiggerOrSmaller() throws {
        let usual = try play(spreads: true)
        for head in [Float(0.85), 1.15] {
            let other = try play(spreads: true, taste: SpatialTaste(head: head)), apart = difference(other, usual)
            #expect((-45 ..< -8).contains(apart), "\(head) 倍时差 \(apart) dB")
            #expect(abs(level(other.joined().map(\.self)) - level(usual.joined().map(\.self))) < 0.5)
        }
    }

    /// 放到一半才算好的：已经备好的照放，然后半秒里换过去，和从头就有的一样。中间不断，也不跳
    @Test func aMapThatComesLateIsBlendedIn() throws {
        let placed = try play(spreads: true), plain = try play(spreads: true, map: nil), late = try play(spreads: true, map: nil, lateMap: Self.map)
        func apart(_ other: [[Float]], _ range: Range<Double>) -> Float {
            let range = Int(range.lowerBound * Double(Self.rate))..<Int(range.upperBound * Double(Self.rate))
            return (0..<2).flatMap { ear in range.map { abs(late[ear][$0] - other[ear][$0]) } }.max()!
        }
        #expect(apart(plain, 0..<1) == 0)
        #expect(apart(placed, 5..<7.5) < 0.01 && apart(plain, 5..<7.5) > 0.02)
        func jump(_ sound: [[Float]]) -> Float { (0..<2).flatMap { ear in (Self.rate..<5 * Self.rate).map { abs(sound[ear][$0] - sound[ear][$0 - 1]) } }.max()! }
        #expect(jump(late) <= 1.05 * max(jump(plain), jump(placed)))
    }

    @MainActor private func engine(in scratch: Scratch, _ store: SpatialStore, _ renderer: SpatialRenderer = .app) -> QueueEngine {
        let engine = QueueEngine(cache: StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 20), placements: store)
        engine.setMutedForTesting()
        engine.apply(renderer: renderer)
        return engine
    }

    private static func track(_ token: Int64, _ file: URL, recording: String? = "song") -> EngineTrack {
        EngineTrack(token: token, songKey: recording ?? "song", recording: recording, location: .file(file))
    }

    /// 坏了的、和这一份对不上的都原样铺开，没有预处理过的也一样
    @MainActor @Test func aSongWithoutAUsableMapIsSpreadAsItIs() async throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        try store.write("damaged", Self.map.prefix(40))
        try store.write("other", Self.map(frames: Self.frames / 2))
        let engine = engine(in: scratch, store), file = try Self.song(in: scratch.folder)
        for (token, name) in ["damaged", "other", "new", nil].enumerated() {
            engine.load(Self.track(Int64(token + 1), file, recording: name), startMs: 0, autoplay: true)
            try await wait("放起来") { engine.positionMs > 500 && engine.stageForTesting != nil }
            #expect(engine.stageForTesting?.hasMapForTesting == false)
        }
        // 坏了的要删掉，不然这首歌再也不会重新算；只是对不上的留着
        #expect(await SpatialMaker.facts("damaged", in: store) == nil && !store.contains("damaged"))
        #expect(await SpatialMaker.facts("other", in: store)?.fits(Double(Self.seconds)) == false && store.contains("other"))
    }

    /// 采样率太高、应用铺不开的放原来的声音，也不算正在铺开，不然会白白替它算。下一首还是要算
    @MainActor @Test func aSongThatCannotBeSpreadDoesNotCount() async throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps")), engine = engine(in: scratch, store)
        defer { withExtendedLifetime(scratch) {} }
        var changes = 0
        engine.onSpreadingChanged = { changes += 1 }
        #expect(engine.isSpreading)
        let wide = try Self.song(in: scratch.folder, rate: 192_000), file = scratch.folder.appending(path: "next.wav")
        try FileManager.default.copyItem(at: wide, to: scratch.folder.appending(path: "wide.wav"))
        try FileManager.default.moveItem(at: try Self.song(in: scratch.folder, rate: Self.rate), to: file)
        engine.load(Self.track(1, scratch.folder.appending(path: "wide.wav")), startMs: 0, autoplay: true)
        engine.enqueueNext(Self.track(2, file))
        try await wait("铺不开") { !engine.isSpreading }
        #expect(engine.spreadsNext && engine.stageForTesting == nil && changes == 1)
    }

    /// 真的用系统播放器放，全程静音：接上处理环节，换地方以后重新备好，关掉开关再拆下来
    @MainActor @Test func theSystemPlayerSpreadsTheSong() async throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        try store.write("song", Self.map)
        let engine = engine(in: scratch, store)
        engine.load(Self.track(1, try Self.song(in: scratch.folder)), startMs: 0, autoplay: true)
        try await wait("接上空间音频") { engine.stageForTesting != nil }
        try await wait("放起来") { engine.positionMs > 900 }
        let stage = try #require(engine.stageForTesting)
        #expect(stage.hasMapForTesting && stage.settle() > 0.8)
        engine.seek(5_000)
        try await wait("跳过去") { engine.positionMs > 5_300 }
        #expect(stage.settle() > 0.8)
        engine.apply(renderer: .none)
        try await wait("拆下来") { engine.stageForTesting == nil }
        try await wait("接着放") { engine.positionMs > 6_300 }
    }

    /// 放到一半才算好的，接着就用上
    @MainActor @Test(arguments: [SpatialRenderer.app, .system]) func aMapMadeDuringTheSongIsUsedAtOnce(_ renderer: SpatialRenderer) async throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        let engine = engine(in: scratch, store, renderer)
        engine.load(Self.track(1, try Self.song(in: scratch.folder)), startMs: 0, autoplay: true)
        try await wait("放起来") { engine.positionMs > 500 && (engine.stageForTesting ?? engine.bedForTesting as AnyObject?) != nil }
        let stage = engine.stageForTesting, bed = engine.bedForTesting
        try store.write("song", Self.map)
        engine.placed("song")
        #expect((stage?.hasMapForTesting ?? bed?.hasMapForTesting) == true)
        try await wait("接着放") { engine.positionMs > 2_000 }
        #expect(stage === engine.stageForTesting && bed === engine.bedForTesting && (bed != nil) == (renderer == .system), "还是原来那一份，没有重新接")
    }

    /// 交给系统时从头就是六声道，应用渲染时不许系统再来一遍，都不用时照系统自己的
    @MainActor @Test func onlyOneSideSpreadsTheSong() async throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        try store.write("song", Self.map)
        let engine = engine(in: scratch, store, .none), file = try Self.song(in: scratch.folder)
        engine.load(Self.track(1, file), startMs: 0, autoplay: true)
        try await wait("放起来") { engine.positionMs > 300 }
        let usual = try #require(engine.spatializationForTesting)
        #expect(!usual.contains(.monoAndStereo) && engine.bedForTesting == nil && engine.stageForTesting == nil)
        engine.apply(renderer: .system)
        #expect(engine.bedForTesting != nil && engine.spatializationForTesting == .multichannel)
        // 从刚才的地方接着放
        try await wait("接着放") { engine.positionMs > 900 }
        #expect(engine.positionMs < 4_000)
        engine.load(Self.track(2, file), startMs: 0, autoplay: true)
        #expect(engine.bedForTesting != nil && engine.spatializationForTesting == .multichannel, "换了一首也一样")
        engine.apply(renderer: .app)
        #expect(engine.bedForTesting == nil)
        try await wait("改由应用渲染") { engine.stageForTesting != nil && engine.spatializationForTesting == [] }
        engine.apply(renderer: .none)
        try await wait("拆下来") { engine.stageForTesting == nil && engine.spatializationForTesting == usual }
    }

    /// 六声道的一样能暂停、跳转、接下一首，显示的是歌本来的格式
    @MainActor @Test func aSixChannelSongPlaysLikeAnyOther() async throws {
        final class Listener: QueueEngineDelegate {
            var details: [AudioDetails] = [], advanced: [Int64] = [], failures: [String] = [], durations: Set<Int64> = []
            func engine(_ engine: QueueEngine, token: Int64, playing: Bool, buffering: Bool) {}
            func engine(_ engine: QueueEngine, token: Int64, position: Int64, duration: Int64) { durations.insert(duration) }
            func engine(_ engine: QueueEngine, didEnd token: Int64) {}
            func engine(_ engine: QueueEngine, didAdvanceTo token: Int64) { advanced.append(token) }
            func engine(_ engine: QueueEngine, didFail token: Int64, message: String, isNetwork: Bool) { failures.append(message) }
            func engine(_ engine: QueueEngine, token: Int64, didRead details: AudioDetails) { self.details.append(details) }
        }
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps")), listener = Listener()
        defer { withExtendedLifetime(scratch) {} }
        try store.write("song", Self.map)
        let engine = engine(in: scratch, store, .system), file = try Self.song(in: scratch.folder, isFlac: true)
        engine.delegate = listener
        engine.load(Self.track(1, file), startMs: 2_000, autoplay: true)
        try await wait("从断点放起来") { engine.positionMs > 2_500 }
        #expect(listener.details.first?.codec == "FLAC" && listener.details.first?.channels == 2)
        #expect(listener.durations.contains { abs($0 - Int64(Self.seconds * 1000)) < 50 })
        engine.pause()
        let paused = engine.positionMs
        try await Task.sleep(for: .milliseconds(200))
        #expect(abs(engine.positionMs - paused) < 300)
        engine.play()
        engine.enqueueNext(Self.track(2, file))
        engine.seek(Int64(Self.seconds * 1000) - 700)
        try await wait("接上下一首") { listener.advanced == [2] && engine.positionMs > 400 && engine.positionMs < 4_000 }
        #expect(engine.bedForTesting != nil && listener.failures.isEmpty)
    }

    /// 变调、卡拉 OK 这些开着时换回普通的，关掉再换回来，都从正在放的地方接着
    @MainActor @Test func aSixChannelSongStepsAsideForOtherEffects() async throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        let engine = engine(in: scratch, store, .system), file = try Self.song(in: scratch.folder)
        engine.load(Self.track(1, file), startMs: 0, autoplay: true)
        engine.enqueueNext(Self.track(2, file))
        try await wait("放起来") { engine.positionMs > 600 }
        var mono = SoundShape()
        mono.mono = true
        engine.apply(try SoundTests.values(mono))
        #expect(engine.bedForTesting == nil && engine.spatializationForTesting == .monoStereoAndMultichannel)
        try await wait("接着放") { engine.positionMs > 900 }
        engine.apply(try SoundTests.values(SoundShape()))
        #expect(engine.bedForTesting != nil)
        try await wait("又铺开") { engine.positionMs > 1_300 }
        #expect(engine.positionMs < 5_000)
    }

    /// 打不开的文件退回普通的条目，由系统播放器自己说放不了
    @MainActor @Test func aSongThatCannotBeUnpackedGoesBackToStereo() async throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        let file = scratch.folder.appending(path: "broken.mp3")
        try Data((0..<4_096).map { UInt8(truncatingIfNeeded: $0 &* 7) }).write(to: file)
        let engine = engine(in: scratch, store, .system)
        engine.load(Self.track(1, file), startMs: 0, autoplay: true)
        #expect(engine.bedForTesting != nil)
        try await wait("退回普通的") { engine.bedForTesting == nil }
    }

    /// 正在接的时候关掉：不能留下一个用不了的接在这首歌上
    @MainActor @Test func turningItOffWhileItIsBeingAttachedLeavesTheSongAlone() async throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        try store.write("song", Self.map)
        let engine = engine(in: scratch, store), file = try Self.song(in: scratch.folder)
        for turn in 0..<12 {
            engine.apply(renderer: .app)
            engine.load(Self.track(Int64(turn + 1), file), startMs: 0, autoplay: true)
            try await Task.sleep(for: .milliseconds(turn * 8))
            engine.apply(renderer: .none)
            try await wait("放起来") { engine.positionMs > 300 }
            #expect(engine.stageForTesting == nil, "第 \(turn) 次")
        }
    }

    @MainActor private func wait(_ what: Comment, until condition: () -> Bool) async throws {
        for _ in 0..<800 where !condition() { try await Task.sleep(for: .milliseconds(10)) }
        #expect(condition(), what)
    }

    // MARK: 算摆法

    @Test func aSongIsPlacedFromItsFile() async throws {
        let scratch = Scratch(), source = SongSource.file(try Self.song(in: scratch.folder))
        defer { withExtendedLifetime(scratch) {} }
        #expect(try await SpatialAnalyst.analyze(source, seconds: Double(Self.seconds), network: Self.network) == Self.map)
        // 文件比标的时长短，多半没下完；只差一点的是编码时补的
        #expect(try await SpatialAnalyst.analyze(source, seconds: Double(Self.seconds) + 0.5, network: Self.network) == Self.map)
        await #expect(throws: SpatialAnalyst.Trouble.incomplete) { try await SpatialAnalyst.analyze(source, seconds: Double(Self.seconds) * 1.2, network: Self.network) }
        // 没有结果就要说没有，不能当成做好了
        await #expect(throws: SpatialAnalyst.Trouble.tooLong) { try await SpatialAnalyst.analyze(source, seconds: 30 * 60, network: Self.network) }
    }

    /// 用户点了暂停，或者系统不让在后台算了，要马上停，不能当成算好了
    @Test func cancellingStopsTheAnalysis() async throws {
        let scratch = Scratch(), source = SongSource.file(try Self.song(in: scratch.folder))
        defer { withExtendedLifetime(scratch) {} }
        for delay in [0, 20, 60] {
            let work = Task { try await SpatialAnalyst.analyze(source, seconds: Double(Self.seconds), network: Self.network) }
            try await Task.sleep(for: .milliseconds(delay))
            work.cancel()
            switch await work.result {
            case .success(let made): #expect(made == Self.map, "来不及停的，结果也要完整")
            case .failure(let error): #expect(error is CancellationError)
            }
        }
    }

    /// 坏了一点也不能用，不然摆得乱七八糟也看不出来
    @Test func aDamagedNetworkIsRefused() throws {
        var network = try Data(contentsOf: Self.network)
        network[network.count / 2] ^= 1
        #expect(network.withUnsafeBytes { neri_spatial_analysis_create(Double(Self.rate), $0.bindMemory(to: UInt8.self).baseAddress!, Int32($0.count), 2) } == nil)
    }

    // MARK: 接的是不是耳机

    @Test func speakersNeverPlayTheSpreadSong() throws {
        let name = "test-\(UUID().uuidString)", defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        var list = HeadphoneList(defaults: defaults)
        #expect(!list.contains(.none) && list.contains(.headphones))
        #expect(!list.contains(.bluetooth(id: "car", isSpatial: false)) && list.contains(.bluetooth(id: "pods", isSpatial: true)))
        // 听过一次自己带空间音频的耳机，后来在控制中心关掉了
        list.learn(.bluetooth(id: "pods", isSpatial: true))
        list.learn(.bluetooth(id: "car", isSpatial: false))
        list.learn(.none)
        #expect(list.contains(.bluetooth(id: "pods", isSpatial: false)) && !list.contains(.bluetooth(id: "car", isSpatial: false)))
        list.set(.bluetooth(id: "enco", isSpatial: false), true)
        list = HeadphoneList(defaults: defaults)
        #expect(list.contains(.bluetooth(id: "enco", isSpatial: false)) && list.contains(.bluetooth(id: "pods", isSpatial: false)))
        list.set(.bluetooth(id: "enco", isSpatial: false), false)
        #expect(!HeadphoneList(defaults: defaults).contains(.bluetooth(id: "enco", isSpatial: false)))
    }

    // MARK: 存起来的摆法

    @Test func placementsAreKeptAndTheOldestGoFirst() throws {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        let store = SpatialStore(folder: scratch.folder.appending(path: "maps"), limit: 1_000)
        #expect(store.read("a") == nil && !store.contains("a") && store.hasRoom)
        try store.write("a", Data(count: 400))
        try store.write("b", Data(count: 8))
        #expect(store.read("a") == Data(count: 400) && store.read("b") == Data(count: 8) && store.contains("b"))
        try store.write("c", Data(count: 550))
        #expect(!store.hasRoom)
        // a 刚听过，最久没用的是 c
        for (name, age) in [("a", 10.0), ("b", 30), ("c", 20)] {
            try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSinceNow: -age)], ofItemAtPath: store.file(name).path)
        }
        try store.write("d", Data(count: 200))
        #expect(store.contains("a") && store.contains("d") && !store.contains("c"))
        store.forget("a")
        #expect(store.read("a") == nil)
    }

    /// 写到一半断掉会剩下空文件，这时要重新算，不能当成“放原曲”
    @Test func anEmptyPlacementIsMadeAgain() throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        let map = Data(count: 400)
        try store.write("a", map)
        try Data().write(to: store.file("a"))
        #expect(store.read("a") == nil && !store.contains("a") && store.name("a") == nil)
        try store.write("a", map)
        #expect(store.read("a") == map)
    }

    /// 算法改了以后，以前存的不再使用，也不再占地方；同一版的重启以后还在
    @Test func placementsFromAnOlderAlgorithmAreDeleted() throws {
        let scratch = Scratch(), folder = scratch.folder.appending(path: "maps")
        defer { withExtendedLifetime(scratch) {} }
        let old = SpatialStore(folder: folder, revision: 1)
        try old.write("a", Data(count: 400))
        try old.write("b", Data(count: 8))
        // 最早的版本没有把版本号写进文件名
        let first = folder.appending(path: "0123.map")
        try Data(count: 9).write(to: first)
        old.dropOutdated()
        #expect(!FileManager.default.fileExists(atPath: first.path))
        #expect(old.contains("a") && old.contains("b"))

        let store = SpatialStore(folder: folder, revision: 2)
        #expect(store.read("a") == nil, "没清以前也不能用")
        store.dropOutdated()
        #expect(store.usedBytes == 0 && !old.contains("a") && !old.contains("b"))
        try store.write("a", Data(count: 7))
        store.dropOutdated()
        #expect(store.read("a") == Data(count: 7))

        let fresh = SpatialStore(folder: scratch.folder.appending(path: "new"), revision: 2)
        fresh.dropOutdated()
        try fresh.write("a", Data(count: 8))
        fresh.dropOutdated()
        #expect(fresh.contains("a"), "新装的应用第一次存的也要留住")
    }

    /// 铺开时不再叠加宽度、环绕、混响和低音，高音照旧；不铺开的歌照用户调的来
    @Test func widthAndReverbStepBackWhileTheSongIsSpread() throws {
        var shape = SoundShape()
        (shape.stereoWidth, shape.surround, shape.reverb, shape.bassDb) = (1.8, 0.8, 0.5, 9)
        let plain = try play(spreads: true), paused = try play(SoundTests.values(shape), spreads: true)
        #expect(difference(paused, plain) < -60)
        #expect(difference(try play(SoundTests.values(shape), spreads: false), try play(spreads: false)) > -20)

        shape.trebleDb = 9
        #expect(difference(try play(SoundTests.values(shape), spreads: true), plain) > -20)
    }

    /// 播到一半关掉空间音频，混响接着就回来，不用等下一首
    @Test func theEffectsComeBackWhenItIsTurnedOffDuringASong() throws {
        var shape = SoundShape()
        shape.reverb = 0.5
        let wet = try play(SoundTests.values(shape), spreads: true, turnsOffHalfway: true), dry = try play(spreads: true, turnsOffHalfway: true)
        let half = wet[0].count / 2
        #expect(difference(wet.map { Array($0[..<half]) }, dry.map { Array($0[..<half]) }) < -60)
        #expect(difference(wet.map { Array($0[half...]) }, dry.map { Array($0[half...]) }) > -20)
    }

    @MainActor @Test func monoSwappedAndKaraokeSoundIsNotSpread() async throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        try store.write("song", Self.map)
        let engine = engine(in: scratch, store)
        engine.load(Self.track(1, try Self.song(in: scratch.folder)), startMs: 0, autoplay: true)
        try await wait("接上空间音频") { engine.stageForTesting != nil }
        var mono = SoundShape()
        mono.mono = true
        engine.apply(try SoundTests.values(mono))
        try await wait("让给单声道") { engine.stageForTesting == nil }
        engine.apply(try SoundTests.values(SoundShape()))
        try await wait("又铺开") { engine.stageForTesting != nil }
    }
}
