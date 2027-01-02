import AVFoundation
import Synchronization
import Testing
@testable import NeriPlayer

/// 立体声铺到四周放：摆法怎么算、怎么放、和音效一起开着时对不对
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

    private static let map = map(frames: frames)

    private static func map(frames: Int) -> Data {
        let core = neri_spatial_analysis_create(Double(rate))!
        defer { neri_spatial_analysis_destroy(core) }
        let song = (0..<frames).flatMap { [mix($0, 0), mix($0, 1)] }, vocals = (0..<frames).flatMap { [vocal($0), vocal($0)] }
        neri_spatial_analysis_push(core, song, vocals, Int32(frames))
        var keeps = false
        let count = neri_spatial_analysis_finish(core, &keeps)
        return Data(bytes: neri_spatial_analysis_data(core), count: Int(count))
    }

    private func song(in folder: URL, isFlac: Bool = false) throws -> URL {
        let url = folder.appending(path: isFlac ? "song.flac" : "song.wav")
        let format = try #require(AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: Double(Self.rate), channels: 2, interleaved: false))
        let file = try AVAudioFile(forWriting: url, settings: isFlac ? [AVFormatIDKey: kAudioFormatFLAC, AVSampleRateKey: Self.rate, AVNumberOfChannelsKey: 2] : [
            AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: Self.rate, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 32, AVLinearPCMIsFloatKey: true
        ])
        let buffer = try #require(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(Self.frames)))
        buffer.frameLength = buffer.frameCapacity
        for channel in 0..<2 { for frame in 0..<Self.frames { buffer.floatChannelData![channel][frame] = Self.mix(frame, channel) } }
        try file.write(from: buffer)
        return url
    }

    /// 像播放时那样一块一块地放，返回两只耳朵听到的。`input` 是空的就放上面那首歌
    private func play(_ values: SoundTarget.Values = .init(), spreads: Bool, isAllowed: Bool = true, turnsOffHalfway: Bool = false, from first: Int = 0, count: Int = frames, input: [[Float]]? = nil) throws -> [[Float]] {
        let scratch = Scratch(), target = SoundTarget(), feed = VocalFeed(target: VocalTarget())
        defer { withExtendedLifetime(scratch) {} }
        target.set(values)
        feed.watch()
        var stage: SpatialStage?
        if spreads {
            let made = SpatialStage(map: Self.map, source: .file(try song(in: scratch.folder)), rate: Self.rate, seconds: Double(Self.seconds), feed: feed) { Issue.record("gave up") }
            #expect(made != nil)
            stage = made
        }
        stage?.set(isAllowed: isAllowed)
        let processor = SoundProcessor(target: target, origin: .other, shiftsPitch: false)
        processor.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block, prior: .init())
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block)
        feed.pin(Int64(first * 1000 / Self.rate))
        stage?.wake()
        stage?.settle()
        guard turnsOffHalfway else { return try roll(feed, processor, stage, from: first, count: count, input: input) }
        let half = count / 2 / Self.block * Self.block
        let begin = try roll(feed, processor, stage, from: first, count: half + Self.block, input: input)
        stage?.set(isAllowed: false)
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
        for channel in 0..<2 {
            let louder = level(ears[channel]) - level(plain[channel]) - 20 * log10(Double(Self.headroom))
            #expect(abs(louder) < 2.5, "第 \(channel) 只耳朵响了 \(louder) dB")
            #expect(ears[channel].allSatisfy { abs($0) < 1 })
        }
    }

    /// 六个方向分别放同一段沙沙声
    @Test func everyDirectionReachesTheEarsDifferently() throws {
        let count = 16_384
        var random = SystemRandomNumberGenerator()
        let noise = (0..<count).map { _ in Float.random(in: -0.1...0.1, using: &random) }, silence = [Float](repeating: 0, count: count)
        func ears(_ speaker: Int) throws -> [[Float]] {
            let bed = (0..<Int(NeriSpatialChannels)).map { $0 == speaker ? noise : silence }
            var out = [silence, silence]
            let isMade = out.withUnsafeMutableBufferPointer { out in
                out[0].withUnsafeMutableBufferPointer { left in
                    out[1].withUnsafeMutableBufferPointer { right in
                        withPointers(bed) { neri_spatial_listen(Double(Self.rate), $0, [left.baseAddress!, right.baseAddress!], Int32(count)) }
                    }
                }
            }
            try #require(isMade)
            return out
        }
        let heard = try [0, 1, 2, 4, 5].reduce(into: [Int: [[Float]]]()) { $0[$1] = try ears($1) }
        // 左前、左后在左耳更响，右边反过来，中间两边一样
        for (speaker, side) in [(0, 1.0), (4, 1), (1, -1), (5, -1)] { #expect(side * (level(heard[speaker]![0]) - level(heard[speaker]![1])) > 3) }
        #expect(abs(level(heard[2]![0]) - level(heard[2]![1])) < 1)
        #expect(abs(level(heard[2]![0]) - level(noise)) < 3)
        // 前面和后面不是只有响度不一样
        for (front, back) in [(0, 4), (1, 5)] {
            let ratio = Float(pow(10, (level(heard[front]!.joined()) - level(heard[back]!.joined())) / 20))
            #expect(difference(heard[back]!.map { $0.map { $0 * ratio } }, heard[front]!, skipping: 2_048) > -10)
        }
    }

    private func withPointers<Result>(_ arrays: [[Float]], _ body: (UnsafePointer<UnsafePointer<Float>>) -> Result) -> Result {
        let copies = arrays.map { array in
            let copy = UnsafeMutablePointer<Float>.allocate(capacity: array.count)
            copy.initialize(from: array, count: array.count)
            return copy
        }
        defer { copies.forEach { $0.deallocate() } }
        return body(copies.map { UnsafePointer($0) })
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

    /// 不能铺开时放原来的声音，响度和铺开时一样，来回切换不会忽大忽小
    @Test func theOriginalPlaysWhenItCannotBeSpread() throws {
        let ears = try play(spreads: true, isAllowed: false, count: 3 * Self.rate)
        for channel in 0..<2 { #expect(ears[channel].indices.allSatisfy { abs(ears[channel][$0] - Self.headroom * Self.mix($0, channel)) < 1e-3 }) }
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

    /// FLAC 跳转以后说的位置可能不准：声音比后台先到时，放原来的，核对过了再铺开。真的跳走以前照样铺开
    @Test func aJumpPlaysTheOriginalUntilThePositionIsChecked() throws {
        let scratch = Scratch(), feed = VocalFeed(target: VocalTarget())
        defer { withExtendedLifetime(scratch) {} }
        let made = SpatialStage(map: Self.map, source: .file(try song(in: scratch.folder, isFlac: true)), rate: Self.rate, seconds: Double(Self.seconds), feed: feed) { Issue.record("gave up") }
        let stage = try #require(made), processor = SoundProcessor(target: SoundTarget(), origin: .other, shiftsPitch: false)
        processor.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block, prior: .init())
        feed.watch()
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: Self.block)
        /// 和原来的声音差多少分贝
        func change(from block: Int, count: Int, isWatched: Bool) throws -> Double {
            let first = block * Self.block, ears = try roll(feed, processor, stage, from: first, count: count * Self.block, isWatched: isWatched)
            let plain = (0..<2).map { channel in ears[channel].indices.map { Self.headroom * Self.mix(first + $0, channel) } }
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
        let made = SpatialStage(map: Self.map, source: .file(try song(in: scratch.folder)), rate: Self.rate, seconds: Double(Self.seconds), feed: feed) { Issue.record("gave up") }
        let stage = try #require(made)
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

    @Test func aMapOfAnotherSongIsRefused() throws {
        let feed = VocalFeed(target: VocalTarget()), source = SongSource.file(URL(filePath: "/nowhere.wav"))
        #expect(SpatialStage(map: Self.map, source: source, rate: Self.rate, seconds: 60, feed: feed, onUnfit: {}) == nil)
        #expect(SpatialStage(map: Self.map.prefix(40), source: source, rate: Self.rate, seconds: 8, feed: feed, onUnfit: {}) == nil)
        #expect(SpatialStage(map: Self.map, source: source, rate: 192_000, seconds: 8, feed: feed, onUnfit: {}) == nil)
    }

    /// 坏了的要删掉，不然这首歌再也不会重新算；只是和这一份对不上的留着
    @MainActor @Test func onlyADamagedMapIsThrownAway() async throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        try store.write("damaged", .map(Self.map.prefix(40)))
        try store.write("other", .map(Self.map(frames: Self.frames / 2)))
        let engine = QueueEngine(cache: StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 20)), file = try song(in: scratch.folder)
        engine.setMutedForTesting()
        engine.apply(placements: store)
        for (token, name) in ["damaged", "other"].enumerated() {
            engine.load(EngineTrack(token: Int64(token + 1), songKey: name, recording: name, location: .file(file)), startMs: 0, autoplay: true)
            try await wait("放起来") { engine.positionMs > 500 }
            #expect(engine.stageForTesting == nil)
        }
        #expect(!store.contains("damaged") && store.contains("other"))
    }

    /// 真的用系统播放器放，全程静音：接上处理环节，换地方以后重新备好，关掉开关再拆下来
    @MainActor @Test func theSystemPlayerSpreadsTheSong() async throws {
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

    /// 正在接的时候关掉：接上一个用不了的，这首歌会一直低 2 dB
    @MainActor @Test func turningItOffWhileItIsBeingAttachedLeavesTheSongAlone() async throws {
        let scratch = Scratch(), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        defer { withExtendedLifetime(scratch) {} }
        try store.write("song", .map(Self.map))
        let engine = QueueEngine(cache: StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 20)), file = try song(in: scratch.folder)
        engine.setMutedForTesting()
        for turn in 0..<12 {
            engine.apply(placements: store)
            engine.load(EngineTrack(token: Int64(turn + 1), songKey: "song", recording: "song", location: .file(file)), startMs: 0, autoplay: true)
            try await Task.sleep(for: .milliseconds(turn * 8))
            engine.apply(placements: nil)
            try await wait("放起来") { engine.positionMs > 300 }
            #expect(engine.stageForTesting == nil, "第 \(turn) 次")
        }
    }

    @MainActor private func wait(_ what: Comment, until condition: () -> Bool) async throws {
        for _ in 0..<800 where !condition() { try await Task.sleep(for: .milliseconds(10)) }
        #expect(condition(), what)
    }

    // MARK: 算摆法

    /// 假装分离：正中间那份就是人声
    private nonisolated static func middle(_ window: Int, _ music: UnsafePointer<Float>, _ vocals: UnsafeMutablePointer<Float>) {
        for frame in 0..<window { (vocals[2 * frame], vocals[2 * frame + 1]) = ((music[2 * frame] + music[2 * frame + 1]) / 2, (music[2 * frame] + music[2 * frame + 1]) / 2) }
    }

    /// 几条线一起算，哪条快哪条慢都不能影响结果
    @Test func severalLanesGiveTheSameResultAsOne() throws {
        let scratch = Scratch(), window = 30_000, source = SongSource.file(try song(in: scratch.folder))
        defer { withExtendedLifetime(scratch) {} }
        let one = try SpatialAnalyst(window: window, lanes: [{ Self.middle(window, $0, $1) }]).analyze(source, seconds: Double(Self.seconds)) {}
        let lanes = [0.0, 0.004, 0.011].map { wait -> SpatialAnalyst.Separate in
            {
                Thread.sleep(forTimeInterval: wait)
                Self.middle(window, $0, $1)
            }
        }
        #expect(try SpatialAnalyst(window: window, lanes: lanes).analyze(source, seconds: Double(Self.seconds)) {} == one)
        if case .map = one {} else { Issue.record("没有算出摆法") }
    }

    /// 一条线等芯片的时候，另一条要接着干
    @Test func lanesWorkAtTheSameTime() throws {
        let scratch = Scratch(), window = 60_000, source = SongSource.file(try song(in: scratch.folder)), busy = Mutex((now: 0, most: 0))
        defer { withExtendedLifetime(scratch) {} }
        let lane: SpatialAnalyst.Separate = {
            busy.withLock { $0 = ($0.now + 1, max($0.most, $0.now + 1)) }
            Thread.sleep(forTimeInterval: 0.02)
            Self.middle(window, $0, $1)
            busy.withLock { $0.now -= 1 }
        }
        _ = try SpatialAnalyst(window: window, lanes: [lane, lane]).analyze(source, seconds: Double(Self.seconds)) {}
        #expect(busy.withLock { $0.most } == 2)
    }

    /// 任何一条线出错、或者条件变了，几条都要停下，不能互相等着不放
    @Test(.timeLimit(.minutes(1))) func anErrorStopsEveryLane() throws {
        struct Broken: Error {}
        let scratch = Scratch(), window = 30_000, source = SongSource.file(try song(in: scratch.folder)), calls = Mutex(0)
        defer { withExtendedLifetime(scratch) {} }
        let good: SpatialAnalyst.Separate = { Self.middle(window, $0, $1) }
        let bad: SpatialAnalyst.Separate = { _, _ in
            Thread.sleep(forTimeInterval: 0.01)
            throw Broken()
        }
        #expect(throws: Broken.self) { try SpatialAnalyst(window: window, lanes: [good, bad]).analyze(source, seconds: Double(Self.seconds)) {} }
        #expect(throws: CancellationError.self) {
            try SpatialAnalyst(window: window, lanes: [good, good]).analyze(source, seconds: Double(Self.seconds)) {
                calls.withLock { $0 += 1 }
                if calls.withLock({ $0 }) > 3 { throw CancellationError() }
            }
        }
        #expect(calls.withLock { $0 } < 8)
        // 文件比标的时长短很多，多半没下完
        #expect(throws: SpatialAnalyst.Trouble.self) { try SpatialAnalyst(window: window, lanes: [good]).analyze(source, seconds: 20) {} }
    }

    /// 频谱原样放回去就是原来的声音，说明前后处理没有接错
    @Test func theVoiceCodecGivesTheSongBack() throws {
        let codec = try #require(neri_voice_codec_create())
        defer { neri_voice_codec_destroy(codec) }
        let window = Int(neri_voice_codec_window(codec)), song = (0..<window).flatMap { [Self.mix($0, 0), Self.mix($0, 1)] }
        #expect(window == 255 * 1_024)
        var spectrum = [UInt16](repeating: 0, count: 4 * 2_048 * 256), back = [Float](repeating: 0, count: song.count)
        neri_voice_codec_analyze(codec, song, &spectrum)
        neri_voice_codec_synthesize(codec, spectrum, &back)
        let gap = (8_192..<song.count - 8_192).map { abs(back[$0] - song[$0]) }.max() ?? 1
        #expect(gap < 2e-3, "差 \(gap)")
    }

    @Test func theRecipeOfTheVoiceNetworkIsComplete() throws {
        let recipe = try PropertyListDecoder().decode(ModelRecipe.self, from: ModelRecipe.data("VoiceNetwork", in: .main))
        #expect(recipe.sources.map(\.name) == ["nvs-m-v1.pte"] && recipe.sources[0].size == 26_636_672)
    }

    @Test func aModelNoChipRunsIsRemovedButNotItsDownload() throws {
        let scratch = Scratch(), files = FileManager.default
        defer { withExtendedLifetime(scratch) {} }
        let built = scratch.folder.appending(path: "network.mlmodelc", directoryHint: .isDirectory)
        try files.createDirectory(at: built, withIntermediateDirectories: true)
        for (name, text) in [("network.mlmodelc/coremldata.bin", "model"), ("weights.pte", "download"), ("model.json", "older note")] {
            try Data(text.utf8).write(to: scratch.folder.appending(path: name))
        }
        #expect(throws: CocoaError.self) { try VoicePackage.fastest(built) { _ in throw CocoaError(.featureUnsupported) } }
        #expect(try files.contentsOfDirectory(atPath: scratch.folder.path).sorted() == ["model.json", "weights.pte"])
        #expect(try String(contentsOf: scratch.folder.appending(path: "weights.pte"), encoding: .utf8) == "download")
    }

    @Test func theModelStaysWhenOneChipRunsIt() throws {
        let scratch = Scratch(), files = FileManager.default
        defer { withExtendedLifetime(scratch) {} }
        let built = scratch.folder.appending(path: "network.mlmodelc", directoryHint: .isDirectory)
        try files.createDirectory(at: built, withIntermediateDirectories: true)
        let onlyGraphics = try VoicePackage.fastest(built) { chip in
            guard chip == .graphics else { throw CocoaError(.featureUnsupported) }
            return 0.3
        }
        #expect(onlyGraphics.chip == .graphics && onlyGraphics.cost == 0.3)
        #expect(try VoicePackage.fastest(built) { $0 == .neural ? 0.5 : 0.2 }.chip == .graphics, "慢的时候挑快的那种")
        #expect(try VoicePackage.fastest(built) { $0 == .neural ? 0.05 : 0.01 }.chip == .neural, "够快就用最省电的")
        #expect(files.fileExists(atPath: built.path))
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

    /// 算法改了以后，以前存的不再使用，也不再占地方；同一版的重启以后还在
    @Test func placementsFromAnOlderAlgorithmAreDeleted() throws {
        let scratch = Scratch(), folder = scratch.folder.appending(path: "maps")
        defer { withExtendedLifetime(scratch) {} }
        let old = SpatialStore(folder: folder, revision: 1)
        try old.write("a", .map(Data(count: 400)))
        try old.write("b", .keepsOriginal)
        old.dropOutdated()
        #expect(old.contains("a") && old.contains("b"))

        let store = SpatialStore(folder: folder, revision: 2)
        #expect(store.read("a") == nil, "没清以前也不能用")
        store.dropOutdated()
        #expect(store.usedBytes == 0 && !old.contains("a") && !old.contains("b"))
        try store.write("a", .map(Data(count: 7)))
        store.dropOutdated()
        #expect(store.read("a") == .map(Data(count: 7)))

        let fresh = SpatialStore(folder: scratch.folder.appending(path: "new"), revision: 2)
        fresh.dropOutdated()
        try fresh.write("a", .keepsOriginal)
        fresh.dropOutdated()
        #expect(fresh.contains("a"), "新装的应用第一次存的也要留住")
    }

    /// 铺开时不再叠加宽度、环绕和混响，均衡器照旧；不铺开的歌照用户调的来
    @Test func widthAndReverbStepBackWhileTheSongIsSpread() throws {
        var shape = SoundShape()
        (shape.stereoWidth, shape.surround, shape.reverb) = (1.8, 0.8, 0.5)
        let plain = try play(spreads: true), paused = try play(SoundTests.values(shape), spreads: true)
        #expect(difference(paused, plain) < -60)
        #expect(difference(try play(SoundTests.values(shape), spreads: false), try play(spreads: false)) > -20)

        shape.bassDb = 9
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
        try store.write("song", .map(Self.map))
        let engine = QueueEngine(cache: StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 20))
        engine.setMutedForTesting()
        engine.apply(placements: store)
        engine.load(EngineTrack(token: 1, songKey: "song", recording: "song", location: .file(try song(in: scratch.folder))), startMs: 0, autoplay: true)
        try await wait("接上空间音频") { engine.stageForTesting != nil }
        var mono = SoundShape()
        mono.mono = true
        engine.apply(try SoundTests.values(mono))
        try await wait("让给单声道") { engine.stageForTesting == nil }
        engine.apply(try SoundTests.values(SoundShape()))
        try await wait("又铺开") { engine.stageForTesting != nil }
    }
}
