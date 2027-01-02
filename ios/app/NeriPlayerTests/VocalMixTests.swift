import AVFoundation
import Testing
@testable import NeriPlayer

/// 人声已经算好之后，混出来的声音对不对
struct VocalMixTests {
    private nonisolated static let rate = 44_100, seconds = 12.0
    private static let frames = Int(Double(rate) * seconds)

    /// 人声是一段慢慢变调的正弦，伴奏是另外两个频率。左右声道不一样，混反了能看出来
    private nonisolated static func vocal(_ frame: Int, _ channel: Int) -> Float {
        let time = Double(frame) / Double(rate)
        return Float(0.2 * sin(2 * .pi * (300 + 20 * time) * time + Double(channel)))
    }

    private nonisolated static func music(_ frame: Int, _ channel: Int) -> Float {
        let time = Double(frame) / Double(rate)
        return Float(0.15 * sin(2 * .pi * 97 * time) + 0.1 * sin(2 * .pi * 1_501 * time + 2 * Double(channel)))
    }

    private func store(in folder: URL, through last: Int? = nil) throws -> VocalStore {
        let layout = try #require(VocalStore.Layout(rate: Self.rate, seconds: Self.seconds))
        let store = try VocalStore(url: folder.appending(path: "vocals"), layout: layout, keeps: false)
        for index in 0..<layout.count where index <= last ?? .max {
            var samples = [Int16](repeating: 0, count: layout.window * 2)
            for frame in 0..<layout.window {
                for channel in 0..<2 { samples[frame * 2 + channel] = Int16((Self.vocal(index * layout.hop + frame, channel) * 32_767).rounded()) }
            }
            try store.write(index, samples)
        }
        return store
    }

    /// 像播放时那样经过系统的解码和处理节点，从 `start` 秒起读到底
    private func render(_ gains: NeriVocalGains, from start: Double = 0, vocals: VocalStore, song: URL) async throws -> [[Float]] {
        let target = VocalTarget()
        target.set(gains)
        let feed = VocalFeed(target: target)
        feed.attach(vocals)
        return try await render(from: start, feed: feed, song: song)
    }

    private func render(from start: Double = 0, feed: VocalFeed, song: URL) async throws -> [[Float]] {
        let asset = AVURLAsset(url: song, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])
        let track = try #require(try await asset.loadTracks(withMediaType: .audio).first)
        let reader = try AVAssetReader(asset: asset)
        reader.timeRange = CMTimeRange(start: CMTime(seconds: start, preferredTimescale: Int32(Self.rate)), duration: .positiveInfinity)
        let output = AVAssetReaderAudioMixOutput(audioTracks: [track], audioSettings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVLinearPCMBitDepthKey: 32, AVLinearPCMIsFloatKey: true, AVLinearPCMIsNonInterleaved: false,
            AVLinearPCMIsBigEndianKey: false, AVSampleRateKey: Self.rate, AVNumberOfChannelsKey: 2
        ])
        output.audioMix = SoundTap.makeMix(for: track.trackID, target: SoundTarget(), origin: .other, vocals: feed, pulse: SoundPulse(), ear: SoundEar(), shiftsPitch: false, prior: NeriLoudness()) { _ in }
        reader.add(output)
        #expect(reader.startReading())
        var channels: [[Float]] = [[], []]
        while let buffer = output.copyNextSampleBuffer() {
            guard let block = buffer.dataBuffer else { continue }
            var samples = [Float](repeating: 0, count: block.dataLength / 4)
            samples.withUnsafeMutableBytes { _ = CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: $0.count, destination: $0.baseAddress!) }
            for index in stride(from: 0, to: samples.count, by: 2) {
                channels[0].append(samples[index])
                channels[1].append(samples[index + 1])
            }
        }
        #expect(reader.status == .completed)
        return channels
    }

    private func song(in folder: URL) throws -> URL {
        let url = folder.appending(path: "song.wav")
        let format = try #require(AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: Double(Self.rate), channels: 2, interleaved: false))
        let file = try AVAudioFile(forWriting: url, settings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: Self.rate, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 32, AVLinearPCMIsFloatKey: true
        ])
        let buffer = try #require(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(Self.frames)))
        buffer.frameLength = buffer.frameCapacity
        for channel in 0..<2 { for frame in 0..<Self.frames { buffer.floatChannelData![channel][frame] = Self.vocal(frame, channel) + Self.music(frame, channel) } }
        try file.write(from: buffer)
        return url
    }

    /// 和理想结果差的能量，相对理想结果的分贝。越小越准
    private func error(_ got: [[Float]], from start: Double = 0, _ wanted: (Int, Int) -> Float) -> Double {
        let first = Int((start * Double(Self.rate)).rounded())
        var noise = 0.0, power = 0.0
        for channel in 0..<2 {
            for (index, value) in got[channel].enumerated() where first + index < Self.frames {
                let ideal = wanted(first + index, channel)
                noise += Double((value - ideal) * (value - ideal))
                power += Double(ideal * ideal)
            }
        }
        return 10 * log10(max(noise, 1e-12) / max(power, 1e-12))
    }

    @Test func fullVolumeOnBothGivesTheOriginal() async throws {
        let scratch = Scratch(), folder = scratch.folder
        defer { withExtendedLifetime(scratch) {} }
        let out = try await render(.init(enabled: true, vocal: 1, accompaniment: 1), vocals: store(in: folder), song: song(in: folder))
        #expect(abs(out[0].count - Self.frames) < 32)
        #expect(error(out) { Self.vocal($0, $1) + Self.music($0, $1) } < -80)
    }

    @Test(arguments: [0, 1.234, 7.5]) func mutingTheVocalsLeavesOnlyTheMusic(start: Double) async throws {
        let scratch = Scratch(), folder = scratch.folder
        defer { withExtendedLifetime(scratch) {} }
        let (vocals, song) = (try store(in: folder), try song(in: folder))
        let out = try await render(.init(enabled: true, vocal: 0, accompaniment: 1), from: start, vocals: vocals, song: song)
        #expect(error(out, from: start) { Self.music($0, $1) } < -60)
        let voice = try await render(.init(enabled: true, vocal: 1.5, accompaniment: 0), from: start, vocals: vocals, song: song)
        #expect(error(voice, from: start) { 1.5 * Self.vocal($0, $1) } < -60)
    }

    @Test func songsStillBeingSeparatedKeepPlaying() async throws {
        let scratch = Scratch(), folder = scratch.folder
        defer { withExtendedLifetime(scratch) {} }
        // 只算好了第一段，后面的照原样放
        let vocals = try store(in: folder, through: 0)
        let feed = VocalFeed(target: VocalTarget())
        feed.attach(vocals)
        #expect(!feed.lacks(0, seconds: 1) && feed.lacks(10_000, seconds: 1))
        let out = try await render(.init(enabled: true, vocal: 0, accompaniment: 1), vocals: vocals, song: song(in: folder))
        let solo = 2 * Self.rate
        #expect(error([Array(out[0].prefix(solo)), Array(out[1].prefix(solo))]) { Self.music($0, $1) } < -60)
        let late = 10 * Self.rate
        #expect(error([Array(out[0].dropFirst(late)), Array(out[1].dropFirst(late))], from: 10) { Self.vocal($0, $1) + Self.music($0, $1) } < -80)
    }

    /// 像音频线程那样一块一块地喂，返回混好的左声道
    @discardableResult
    private nonisolated func play(_ feed: VocalFeed, from first: Int, count: Int, _ sample: (Int, Int) -> Float = { Self.vocal($0, $1) + Self.music($0, $1) }) -> [Float] {
        var mixed: [Float] = []
        for start in stride(from: first, to: first + count, by: 1_024) {
            var left = (0..<1_024).map { sample(start + $0, 0) }, right = (0..<1_024).map { sample(start + $0, 1) }
            left.withUnsafeMutableBufferPointer { left in
                right.withUnsafeMutableBufferPointer { right in
                    _ = feed.process(
                        channels: [left.baseAddress!, right.baseAddress!], count: 2, stride: 1, frames: 1_024,
                        time: CMTimeRange(start: CMTime(value: Int64(start), timescale: Int32(Self.rate)), duration: CMTime(value: 1_024, timescale: Int32(Self.rate)))
                    )
                }
            }
            mixed += left
        }
        return mixed
    }

    private func isOriginal(_ mixed: [Float], from first: Int) -> Bool { mixed.indices.allSatisfy { abs(mixed[$0] - Self.vocal(first + $0, 0) - Self.music(first + $0, 0)) < 1e-3 } }

    /// 跳转要过一会儿才到，这中间放的还是原来那里。拿它核对出来的结果不能算到新的地方
    @Test func theOldPlaceDoesNotSpeakForTheNewOne() throws {
        let scratch = Scratch(), folder = scratch.folder
        defer { withExtendedLifetime(scratch) {} }
        let target = VocalTarget(), feed = VocalFeed(target: target), new = 6 * Self.rate
        target.set(.init(enabled: true, vocal: 0, accompaniment: 1))
        feed.attach(try store(in: folder))
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: 1_024)
        play(feed, from: 0, count: 8_192)
        feed.pin(6_000)
        _ = feed.takeProbe()
        play(feed, from: 8_192, count: 8_192)
        let old = try #require(feed.takeProbe())
        #expect(old.frame < Self.rate)
        for _ in 0..<3 { feed.settle(.lost, turn: old.turn) }
        let mixed = play(feed, from: new, count: 16_384)
        #expect(!feed.isLostNow && !isOriginal(Array(mixed.suffix(4_096)), from: new + 12_288))
        #expect(try #require(feed.takeProbe()).frame >= Int64(new))
    }

    /// 跳转完成了，新地方的声音还没来，人声也还没算好。旧地方对不上的结果这时才到，照样要等人声
    @Test func aLateMismatchDoesNotStopTheWaiting() throws {
        let scratch = Scratch(), folder = scratch.folder
        defer { withExtendedLifetime(scratch) {} }
        let target = VocalTarget(), feed = VocalFeed(target: target)
        target.set(.init(enabled: true, vocal: 0, accompaniment: 1))
        feed.attach(try store(in: folder, through: 0))
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: 1_024)
        play(feed, from: 0, count: 8_192)
        feed.pin(9_000)
        play(feed, from: 8_192, count: 8_192)
        let old = try #require(feed.takeProbe())
        #expect(feed.lacks(9_000, seconds: 1))
        feed.land()
        feed.settle(.lost, turn: old.turn)
        #expect(!feed.isLostNow && feed.lacks(9_000, seconds: 1))
    }

    /// 音频线程不停地跳，分离线程同时来拿。拿到的每一段都要是它说的那个位置的，跳完以后也还取得到
    @Test func probesAreNeverMixedUp() async throws {
        let target = VocalTarget(), feed = VocalFeed(target: target)
        target.set(.init(enabled: true, vocal: 0, accompaniment: 1))
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: 1_024)
        let until = ContinuousClock.now + .seconds(1)
        async let taken: (all: Int, wrong: Int) = Task.detached {
            var all = 0, wrong = 0
            while ContinuousClock.now < until {
                guard let probe = feed.takeProbe() else { continue }
                all += 1
                if probe.samples.indices.contains(where: { probe.samples[$0] != Float(probe.frame) + Float($0) }) { wrong += 1 }
                feed.settle([.lost, .quiet, .shift(3)][all % 3], turn: probe.turn)
            }
            return (all, wrong)
        }.value
        async let jumps: Int = Task.detached {
            var count = 0
            while ContinuousClock.now < until {
                self.play(feed, from: (count * 7_919 % 100) * 5_000, count: 4_096 + count % 3 * 1_024) { frame, _ in Float(frame) }
                count += 1
            }
            return count
        }.value
        let (all, wrong) = await taken
        #expect(await jumps > 100 && all > 20 && wrong == 0, "拿了 \(all) 段，\(wrong) 段不对")
        play(feed, from: 500_000, count: 8_192) { frame, _ in Float(frame) }
        #expect(try #require(feed.takeProbe()).frame == 500_000)
    }

    /// 播放器放的和分离用的对不上时放原声，不去乱减；跳到别处以后重新来过
    @Test func aMismatchKeepsTheOriginal() async throws {
        let scratch = Scratch(), folder = scratch.folder
        defer { withExtendedLifetime(scratch) {} }
        let vocals = try store(in: folder), target = VocalTarget()
        target.set(.init(enabled: true, vocal: 0, accompaniment: 1))
        let feed = VocalFeed(target: target)
        feed.attach(vocals)
        #expect(feed.covers(0, seconds: 1) && !feed.lacks(0, seconds: 1))
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: 1_024)
        #expect(!isOriginal(Array(play(feed, from: 0, count: 8_192).suffix(4_096)), from: 4_096))
        for time in 1...3 {
            let from = time * 8_192, old = try #require(feed.takeProbe())
            #expect(!feed.hasGivenUp)
            feed.settle(.lost, turn: old.turn)
            // 已经知道对不上了，等多久也没用
            #expect(feed.isLostNow && !feed.covers(0, seconds: 1) && !feed.lacks(0, seconds: 1))
            #expect(isOriginal(Array(play(feed, from: from, count: 8_192).suffix(4_096)), from: from + 4_096))
        }
        #expect(feed.hasGivenUp && feed.takeProbe() == nil)
        #expect(VocalWorker.Phase.blocked(.mismatch).allowsWaiting && !VocalWorker.Phase.blocked(.format).allowsWaiting && VocalWorker.Phase.preparing.allowsWaiting)
        feed.pin(1_000)
        #expect(!feed.hasGivenUp && !feed.isLostNow)
        play(feed, from: Self.rate, count: 8_192)
        let old = try #require(feed.takeProbe())
        feed.pin(3_000)
        #expect(feed.covers(3_000, seconds: 1))
        // 跳走以前取的那一段，这时才核对完
        feed.settle(.lost, turn: old.turn)
        #expect(!feed.isLostNow && feed.needsProbe)
        #expect(feed.takeProbe() == nil, "不能再拿原来那里的去核对，边下边放时要等很久")
        // 新的地方已经取好了一段，原来那里的才核对完，不能把新的丢掉
        _ = try await render(feed: feed, song: song(in: folder))
        let new = try #require(feed.takeProbe())
        feed.settle(.lost, turn: old.turn)
        #expect(!feed.isLostNow && feed.takeProbe()?.turn == new.turn)
        feed.settle(.lost, turn: feed.turn)
        feed.settle(.shift(12), turn: feed.turn)
        #expect(!feed.isLostNow)
    }

    /// 发热时放慢，最热时也只有跟不上播放的设备才停
    @Test func heatSlowsSeparationDown() throws {
        for heat in [ProcessInfo.ThermalState.nominal, .fair] {
            let pace = try #require(VocalWorker.Pace.at(heat, cost: 0.6))
            #expect(pace.limit == .infinity && pace.rest(after: 2, idle: 0, ahead: 60) == 0)
        }
        let serious = try #require(VocalWorker.Pace.at(.serious, cost: 0.6))
        #expect(serious.limit == .infinity && serious.rest(after: 4.5, idle: 0, ahead: 60) == 4.5)
        #expect(serious.rest(after: 4.5, idle: 3, ahead: 60) == 1.5, "中途被叫醒，剩下的照样要歇")
        #expect(serious.rest(after: 4.5, idle: 0, ahead: 11) == 1 && serious.rest(after: 4.5, idle: 0, ahead: 5) < 0, "快断的时候先算")
        let critical = try #require(VocalWorker.Pace.at(.critical, cost: 0.17))
        #expect(critical.limit == 20 && critical.rest(after: 1.5, idle: 0, ahead: 0) == 1.5 && critical.rest(after: 1.5, idle: 2, ahead: 0) < 0)
        #expect(critical.rest(after: 3_600, idle: 0, ahead: 0) == 10)
        #expect(VocalWorker.Pace.at(.critical, cost: 0.6) == nil)
    }

    /// 关掉伴奏再打开是重新开始，之前对不上的次数不算进来
    @Test func openingAgainStartsTheCountOver() async throws {
        let scratch = Scratch(), folder = scratch.folder
        defer { withExtendedLifetime(scratch) {} }
        let vocals = try store(in: folder), target = VocalTarget()
        target.set(.init(enabled: true, vocal: 0, accompaniment: 1))
        let feed = VocalFeed(target: target)
        feed.attach(vocals)
        for _ in 0..<3 { feed.settle(.lost, turn: feed.turn) }
        #expect(feed.isLostNow)
        feed.attach(vocals)
        _ = try await render(feed: feed, song: song(in: folder))
        let probe = try #require(feed.takeProbe())
        feed.settle(.lost, turn: probe.turn)
        #expect(feed.needsProbe, "第一次对不上还要再试")
    }

    /// 关掉伴奏分离再打开，一直接着放没有跳过，也要重新核对
    @Test func turningItOnAgainTriesOnceMore() throws {
        let scratch = Scratch(), folder = scratch.folder, target = VocalTarget(), feed = VocalFeed(target: target)
        defer { withExtendedLifetime(scratch) {} }
        target.set(.init(enabled: true, vocal: 0, accompaniment: 1))
        feed.attach(try store(in: folder))
        let worker = VocalWorker(folder: folder) { _ in }
        defer { worker.close() }
        worker.set(isOn: true, model: nil, keeps: true)
        worker.set(songs: [.init(token: 1, source: .file(folder), rate: Self.rate, seconds: Self.seconds, feed: feed)])
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: 1_024)
        for time in 0..<3 {
            play(feed, from: time * 8_192, count: 8_192)
            feed.settle(.lost, turn: try #require(feed.takeProbe()).turn)
        }
        #expect(feed.hasGivenUp)
        // 只是改了别的，不算重新打开
        worker.set(isOn: true, model: nil, keeps: false)
        #expect(feed.hasGivenUp)
        worker.set(isOn: false, model: nil, keeps: false)
        worker.set(isOn: true, model: nil, keeps: false)
        #expect(!feed.hasGivenUp && feed.needsProbe)
        // 核对好以前还是原声，好了以后接着分开
        #expect(isOriginal(play(feed, from: 24_576, count: 8_192), from: 24_576))
        feed.settle(.shift(0), turn: try #require(feed.takeProbe()).turn)
        #expect(!isOriginal(Array(play(feed, from: 32_768, count: 16_384).suffix(4_096)), from: 32_768 + 12_288))
    }

    /// 长短不一的 MP3 每跳一次错开的都不一样。新地方核对好以前放原声，不能照原来那里的去减
    @Test func anOffsetOnlyCountsWhereItWasFound() throws {
        let scratch = Scratch(), folder = scratch.folder, target = VocalTarget(), feed = VocalFeed(target: target), new = 6 * Self.rate
        defer { withExtendedLifetime(scratch) {} }
        target.set(.init(enabled: true, vocal: 0, accompaniment: 1))
        feed.attach(try store(in: folder))
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: 1_024)
        /// 播放器报的位置比真的早这么多
        func played(from first: Int, count: Int, late: Int) -> [Float] { play(feed, from: first, count: count) { Self.vocal($0 + late, $1) + Self.music($0 + late, $1) } }
        func isMusic(_ mixed: ArraySlice<Float>, from first: Int) -> Bool { zip(mixed, first...).allSatisfy { abs($0 - Self.music($1, 0)) < 2e-3 } }
        _ = played(from: 0, count: 8_192, late: 700)
        feed.settle(.shift(700), turn: try #require(feed.takeProbe()).turn)
        #expect(isMusic(played(from: 8_192, count: 16_384, late: 700).suffix(4_096), from: 8_192 + 12_288 + 700))
        // 跳转还没到，放的仍是原来那里，伴奏里不能忽然冒出一下原唱
        feed.pin(6_000)
        #expect(isMusic(played(from: 24_576, count: 4_096, late: 700)[...], from: 24_576 + 700))
        feed.land()
        let first = played(from: new, count: 8_192, late: -300)
        #expect(zip(first, (new - 300)...).allSatisfy { abs($0 - Self.vocal($1, 0) - Self.music($1, 0)) < 1e-3 })
        feed.settle(.shift(-300), turn: try #require(feed.takeProbe()).turn)
        let rest = played(from: new + 8_192, count: 16_384, late: -300)
        #expect(isMusic(rest.suffix(4_096), from: new + 8_192 + 12_288 - 300))
        // 换过去是慢慢变的，没有突然跳一下
        let whole = first + rest, steps = zip(whole, whole.dropFirst()).map { abs($0 - $1) }
        #expect(try #require(steps.max()) < 0.05)
    }

    /// 从没错开过的歌，跳到哪里都马上只剩伴奏，不先漏一段原唱
    @Test func aSongThatNeverDriftsKeepsItsVocalsOut() throws {
        let scratch = Scratch(), folder = scratch.folder, target = VocalTarget(), feed = VocalFeed(target: target), new = 6 * Self.rate
        defer { withExtendedLifetime(scratch) {} }
        target.set(.init(enabled: true, vocal: 0, accompaniment: 1))
        feed.attach(try store(in: folder))
        feed.prepare(sampleRate: Double(Self.rate), maxFrames: 1_024)
        play(feed, from: 0, count: 8_192)
        feed.settle(.shift(0), turn: try #require(feed.takeProbe()).turn)
        feed.pin(6_000)
        feed.land()
        #expect(zip(play(feed, from: new, count: 4_096), new...).allSatisfy { abs($0 - Self.music($1, 0)) < 2e-3 })
    }

    /// 长短不一的 MP3 跳转以后能差出大半秒，也要找得回来
    @Test func farOffPlacesAreFound() {
        var state: UInt32 = 7
        let whole = (0..<200_000).map { _ in state = state &* 1_664_525 &+ 1_013_904_223; return Float(Int32(bitPattern: state)) / 4_294_967_296 }
        #expect(DecoderMatch.offset(of: Array(whole[61_234..<61_234 + VocalFeed.probeFrames]), in: whole) == 61_234)
        #expect(DecoderMatch.offset(of: [Float](repeating: 0, count: 4_096), in: whole) == nil)
        // 找到歌尾的静音时不能当成对上了
        let ending = (0..<200_000).map { $0 < 100_000 ? Self.strike(110, $0) : 0 }
        #expect(DecoderMatch.offset(of: (0..<VocalFeed.probeFrames).map { Self.strike(1_700, $0) }, in: ending) == nil)
    }

    /// 半秒敲一下，敲完慢慢静下来
    private static func strike(_ pitch: Double, _ frame: Int) -> Float {
        let time = Double(frame) / 44_100
        return Float(0.5 * exp(-12 * time.truncatingRemainder(dividingBy: 0.5)) * sin(2 * .pi * pitch * time))
    }

    /// 换了采样率要另起一份，旧的那份可能还在音频线程上读着
    @Test func replacingAStoreLeavesTheOldOneReadable() throws {
        let scratch = Scratch(), url = scratch.folder.appending(path: "vocals")
        let old = try VocalStore(url: url, layout: #require(.init(rate: 44_100, seconds: 30)), keeps: true)
        try old.write(3, [Int16](repeating: 7, count: old.layout.window * 2))
        let new = try VocalStore(url: url, layout: #require(.init(rate: 48_000, seconds: 5)), keeps: true)
        #expect(!new.isDone(3))
        let track = old.track
        #expect(old.isDone(3))
        #expect(track.samples?[3 * old.layout.window * 2 + 100] == 7)
        try new.write(0, [Int16](repeating: 9, count: new.layout.window * 2))
        let same = try VocalStore(url: url, layout: new.layout, keeps: true)
        #expect(same.isDone(0))
        #expect(same.track.samples?[50] == 9)
    }

    /// 解码用的采样率和文件写的不一样时，跳着读和从头读要落在同一个地方
    @Test func seekingWorksAtADifferentRate() throws {
        let scratch = Scratch(), url = scratch.folder.appending(path: "low.wav")
        let format = try #require(AVAudioFormat(standardFormatWithSampleRate: 22_050, channels: 1))
        let buffer = try #require(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 22_050 * 6))
        buffer.frameLength = buffer.frameCapacity
        // 频率一直在升，错开一点就对不上
        for index in 0..<Int(buffer.frameLength) { buffer.floatChannelData![0][index] = 0.5 * sinf(Float(Double(index) * (0.02 + Double(index) * 1e-6))) }
        try AVAudioFile(forWriting: url, settings: format.settings).write(from: buffer)

        let start = 120_000, count = 4096
        var whole = [Float](repeating: 0, count: (start + count) * 2), part = [Float](repeating: 0, count: count * 2)
        _ = try whole.withUnsafeMutableBufferPointer { try SongDecoder(.file(url), rate: 44_100) { false }.read(from: 0, count: start + count, into: $0.baseAddress!) }
        #expect(try part.withUnsafeMutableBufferPointer { try SongDecoder(.file(url), rate: 44_100) { false }.read(from: Int64(start), count: count, into: $0.baseAddress!) } == count)
        let worst = part.indices.map { abs(part[$0] - whole[start * 2 + $0]) }.max() ?? 1
        #expect(worst < 0.02)
    }
}
