import AVFoundation
import Testing
@testable import NeriPlayer

/// 铺成六声道交给系统的：给播放器的文件对不对，音频线程上当场铺得对不对
struct SpatialBedTests {
    private static let rate = 44_100, seconds = 8, frames = rate * seconds, block = 4_096, channels = SpatialBed.channels
    private static let headroom: Float = 0.794
    private enum Speaker { static let left = 0, right = 1, centre = 2, low = 3, backLeft = 4, backRight = 5 }

    private nonisolated final class Notes: @unchecked Sendable { var map: Data?; var unfit = 0 }

    private func bed(_ file: URL, _ map: Data? = nil, _ taste: SpatialTaste = .init(), notes: Notes = Notes()) async throws -> SpatialBed {
        let knobs = SpatialKnobs()
        knobs.set(taste)
        notes.map = map
        let bed = SpatialBed(source: .file(file), knobs: knobs, placement: { notes.map }) { notes.unfit += 1 }
        _ = try await bed.dataForTesting(at: 0, count: 1)
        return bed
    }

    /// 像系统那样一块一块地给，返回交回去的六路
    private func play(_ bed: SpatialBed, _ values: SoundTarget.Values = .init(), through parts: [Range<Int>], block: Int = Self.block, before: [Int: () -> Void] = [:]) -> [[Float]] {
        let target = SoundTarget()
        target.set(values)
        let processor = SoundProcessor(target: target, origin: .other, shiftsPitch: false), leads = [0] + bed.leadsForTesting
        processor.prepare(sampleRate: Double(Self.rate), maxFrames: block, prior: .init(), isSpread: true)
        let memory = UnsafeMutablePointer<Float>.allocate(capacity: Self.channels * block)
        defer { memory.deallocate() }
        let pointers = (0..<Self.channels).map { memory + $0 * block }
        var out = [[Float]](repeating: [], count: Self.channels), turn = 0
        for part in parts {
            for start in stride(from: part.lowerBound, to: part.upperBound, by: block) {
                let count = min(block, part.upperBound - start)
                memory.update(repeating: 0, count: Self.channels * block)
                for index in 0..<count {
                    for (pair, lead) in leads.enumerated() where start + index + lead < Self.frames {
                        for channel in 0..<2 { pointers[2 * pair + channel][index] = SpatialTests.mix(start + index + lead, channel) }
                    }
                }
                before[turn]?()
                turn += 1
                processor.process(channels: pointers, stride: 1, frames: count, through: bed, at: Int64(start))
                for channel in 0..<Self.channels { out[channel].append(contentsOf: UnsafeBufferPointer(start: pointers[channel], count: count)) }
            }
        }
        return out
    }

    private func level(_ samples: some Collection<Float>) -> Double { 10 * log10(samples.reduce(1e-12) { $0 + Double($1 * $1) } / Double(samples.count)) }

    /// `one` 比 `other` 差多少分贝
    private func difference(_ one: some Collection<Float>, _ other: some Collection<Float>) -> Double {
        level(zip(one, other).map { $0 - $1 }) - level(other)
    }

    // MARK: 给播放器的文件

    @Test func thePlayerGetsSixChannelsWithAnEarlyCopy() async throws {
        let scratch = Scratch(), bed = try await bed(try SpatialTests.song(in: scratch.folder))
        defer { withExtendedLifetime(scratch) {} }
        let leads = bed.leadsForTesting, whole = try #require(try await bed.dataForTesting(at: 0, count: .max)), file = scratch.folder.appending(path: "bed.caf")
        try whole.write(to: file)
        let opened = try AVAudioFile(forReading: file), format = opened.processingFormat
        #expect(Int(format.channelCount) == Self.channels && Int(format.sampleRate) == Self.rate && Int(opened.length) == Self.frames)
        #expect(format.channelLayout?.layoutTag == kAudioChannelLayoutTag_MPEG_5_1_A)
        let buffer = try #require(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(Self.frames)))
        try opened.read(into: buffer)
        let sound = (0..<Self.channels).map { Array(UnsafeBufferPointer(start: buffer.floatChannelData![$0], count: Self.frames)) }
        // 早到的有两份，后一份要早到够核心往后看，前一份正好接在中间
        #expect(leads.count == 2 && leads[0] * 2 == leads[1] && leads[0] < 4_096 && leads[1] > 4_096)
        for (pair, lead) in ([0] + leads).enumerated() {
            for channel in 0..<2 {
                #expect((0..<Self.frames - lead).allSatisfy { abs(sound[2 * pair + channel][$0] - SpatialTests.mix($0 + lead, channel)) < 1e-5 })
                #expect(sound[2 * pair + channel].suffix(lead).allSatisfy { $0 == 0 })
            }
        }
        // 播放器从哪里要、一次要多少都行，跨着文件头也行
        for (offset, count) in [(0, 2), (3, 200), (1_000_003, 77_777), (40, 300_001), (whole.count - 9, 9), (whole.count - 50_000, 90_000)] {
            #expect(try await bed.dataForTesting(at: Int64(offset), count: count) == whole.dropFirst(offset).prefix(count))
        }
        #expect(bed.details?.codec == "PCM" && bed.details?.channels == 2)
    }

    /// 耳机收不到的高采样率先降下来，不然要多算一倍
    @Test func highRatesAreBroughtDown() {
        #expect([44_100.0, 48_000, 32_000].map(SpatialBed.rate) == [44_100, 48_000, 32_000])
        #expect([88_200.0, 176_400].map(SpatialBed.rate) == [44_100, 44_100])
        #expect([96_000.0, 192_000, 22_050, 24_000, 8_000].map(SpatialBed.rate) == [48_000, 48_000, 44_100, 48_000, 48_000])
    }

    // MARK: 当场铺开

    /// 左右原样放在两侧，不补音色的话就是原来的声音，一帧都不晚。从中间开始放也一样
    @Test func withoutAMapTheSidesAreTheSongItself() async throws {
        let scratch = Scratch(), bed = try await bed(try SpatialTests.song(in: scratch.folder), nil, SpatialTaste(way: .plain, tone: 0))
        defer { withExtendedLifetime(scratch) {} }
        for first in [0, 3 * Self.rate + 17] {
            let out = play(bed, through: [first..<Self.frames])
            for channel in [Speaker.left, Speaker.right] {
                let apart = difference(out[channel], (first..<Self.frames).map { Self.headroom * SpatialTests.mix($0, channel) })
                #expect(apart < -45, "第 \(channel) 路差 \(apart) dB")
            }
            for channel in [Speaker.centre, Speaker.low, Speaker.backLeft, Speaker.backRight] { #expect(out[channel].allSatisfy { abs($0) < 1e-4 }) }
        }
    }

    /// 人声在正中，乐器在四周，低音那一路空着，加起来和原来差不多响
    @Test func aPreparedSongIsPutInPlace() async throws {
        let scratch = Scratch(), bed = try await bed(try SpatialTests.song(in: scratch.folder), SpatialTests.map, SpatialTaste(way: .placed))
        defer { withExtendedLifetime(scratch) {} }
        let out = play(bed, through: [0..<Self.frames]), voice = (0..<Self.frames).map(SpatialTests.vocal)
        // 有人唱的时候正中最响，没人唱的时候几乎没有
        func centre(_ isSinging: Bool) -> Double { level(out[Speaker.centre].indices.filter { ($0 % (2 * Self.rate) < Self.rate) == isSinging && $0 % Self.rate > 8_192 && $0 % (2 * Self.rate) < 2 * Self.rate - 8_192 }.filter { isSinging || $0 % (2 * Self.rate) > Int(1.5 * Double(Self.rate)) }.map { out[Speaker.centre][$0] }) }
        #expect(centre(true) - centre(false) > 6)
        // 左边还有底鼓。这样合成的人声模型没有把握，不会自动抬高
        #expect(level(out[Speaker.centre]) > level(out[Speaker.left]) - 5 && level(voice) < 0)
        #expect(out[Speaker.low].allSatisfy { $0 == 0 })
        #expect(out.allSatisfy { $0.allSatisfy { abs($0) < 1 } })
        let original = (0..<2).map { channel in (0..<Self.frames).map { SpatialTests.mix($0, channel) } }
        func power(_ all: [[Float]]) -> Double { all.reduce(0) { $0 + pow(10, level($1) / 10) } }
        let louder = 10 * log10(power(out) / power(original)) - 20 * log10(Double(Self.headroom))
        #expect(abs(louder) < 2.5, "响了 \(louder) dB")
    }

    /// 跳到别处和直接从那里开始放一样，不带上一处的尾音
    @Test func aJumpStartsCleanly() async throws {
        let scratch = Scratch(), file = try SpatialTests.song(in: scratch.folder), there = 5 * Self.rate..<7 * Self.rate
        defer { withExtendedLifetime(scratch) {} }
        let taste = SpatialTaste(way: .placed)
        let jumped = play(try await bed(file, SpatialTests.map, taste), through: [0..<Self.rate, there]), fresh = play(try await bed(file, SpatialTests.map, taste), through: [there])
        for channel in 0..<Self.channels {
            let gap = zip(jumped[channel].dropFirst(Self.rate), fresh[channel]).map { abs($0 - $1) }.max() ?? 1
            #expect(gap < 5e-3, "第 \(channel) 路差 \(gap)")
        }
    }

    /// 滑块拨到哪里，正在放的接着就变，中间不断
    @Test func aSliderIsHeardAtOnce() async throws {
        let scratch = Scratch(), file = try SpatialTests.song(in: scratch.folder)
        defer { withExtendedLifetime(scratch) {} }
        let knobs = SpatialKnobs(), map = SpatialTests.map
        knobs.set(SpatialTaste(way: .plain, calibrates: false, tone: 0))
        let bed = SpatialBed(source: .file(file), knobs: knobs, placement: { map }, onUnfit: {})
        _ = try await bed.dataForTesting(at: 0, count: 1)
        let turn = 20, at = turn * Self.block
        let out = play(bed, through: [0..<Self.frames], before: [turn: { knobs.set(SpatialTaste(way: .plain, calibrates: false, tone: 0, balance: 6)) }])
        func lean(_ range: Range<Int>) -> Double { level(out[Speaker.right][range]) - level(out[Speaker.left][range]) }
        let usual = (0..<2).map { channel in level((at + 8_192..<2 * at).map { SpatialTests.mix($0, channel) }) }
        #expect(abs(lean(at + 8_192..<2 * at) - (usual[1] - usual[0]) - 6) < 0.5)
        for start in Swift.stride(from: at - 8_192, to: at + 8_192, by: 512) { #expect(level(out[Speaker.left][start..<start + 512]) > -60) }
    }

    /// 放到一半才算好的：在那以前和没有摆法一样，过半秒就和从头就有的一样。中间不断，也不跳
    @Test func aMapThatComesLateIsBlendedIn() async throws {
        let scratch = Scratch(), file = try SpatialTests.song(in: scratch.folder), notes = Notes(), whole = 0..<Self.frames
        defer { withExtendedLifetime(scratch) {} }
        let placed = play(try await bed(file, SpatialTests.map), through: [whole]), plain = play(try await bed(file), through: [whole]), bed = try await bed(file, notes: notes)
        let turn = 40, at = turn * Self.block
        let late = play(bed, through: [whole], before: [turn: {
            notes.map = SpatialTests.map
            bed.place()
            #expect(bed.hasMapForTesting)
        }])
        func apart(_ other: [[Float]], _ range: Range<Int>) -> Float { (0..<Self.channels).flatMap { channel in range.map { abs(late[channel][$0] - other[channel][$0]) } }.max()! }
        #expect(apart(plain, 0..<at) == 0)
        let settled = at + 2 * Self.rate..<Self.frames - Self.block
        #expect(apart(placed, settled) < 0.01 && apart(plain, settled) > 0.02)
        func jump(_ sound: [[Float]]) -> Float { sound.flatMap { part in (at - Self.rate..<at + 2 * Self.rate).map { abs(part[$0] - part[$0 - 1]) } }.max()! }
        #expect(jump(late) <= 1.05 * max(jump(plain), jump(placed)))
    }

    /// 算好了却再也没轮到放，跟着一起收掉；坏了的不用，以后来的好的照样能用
    @Test func aMapNobodyPicksUpIsHarmless() async throws {
        let scratch = Scratch(), notes = Notes(), bed = try await bed(try SpatialTests.song(in: scratch.folder), notes: notes)
        defer { withExtendedLifetime(scratch) {} }
        notes.map = SpatialTests.map.prefix(60)
        bed.place()
        #expect(!bed.hasMapForTesting)
        notes.map = SpatialTests.map
        for _ in 0..<3 { bed.place() }
        #expect(bed.hasMapForTesting)
    }

    /// 音效先加好再铺开，和铺开以后再加差不多
    @Test func soundEffectsApplyToSixChannels() async throws {
        let scratch = Scratch(), file = try SpatialTests.song(in: scratch.folder)
        defer { withExtendedLifetime(scratch) {} }
        let taste = SpatialTaste(way: .plain, tone: 0)
        var shape = SoundShape()
        shape.trebleDb = 9
        let plain = play(try await bed(file, nil, taste), through: [0..<Self.frames]), louder = play(try await bed(file, nil, taste), try SoundTests.values(shape), through: [0..<Self.frames])
        #expect(difference(louder[Speaker.left], plain[Speaker.left]) > -20)
        // 低音、混响和宽度不叠加
        (shape.trebleDb, shape.bassDb, shape.reverb, shape.stereoWidth) = (0, 9, 0.5, 1.8)
        #expect(difference(play(try await bed(file, nil, taste), try SoundTests.values(shape), through: [0..<Self.frames])[Speaker.left], plain[Speaker.left]) < -45)
    }

    /// 交给系统时房间由系统加，我们的那一项不起作用
    @Test func theRoomIsLeftToTheSystem() async throws {
        let scratch = Scratch(), file = try SpatialTests.song(in: scratch.folder), part = 2 * Self.rate..<4 * Self.rate
        defer { withExtendedLifetime(scratch) {} }
        let usual = play(try await bed(file, SpatialTests.map), through: [part]), more = play(try await bed(file, SpatialTests.map, SpatialTaste(room: 2)), through: [part])
        #expect(usual == more)
    }

    /// 系统一次给多少由它定，给得少时只有最开头来不及铺
    @Test(arguments: [256, 1_000, 2_048, 8_192]) func anyBlockSizeSoundsTheSame(_ block: Int) async throws {
        let scratch = Scratch(), file = try SpatialTests.song(in: scratch.folder), part = 2 * Self.rate..<5 * Self.rate
        defer { withExtendedLifetime(scratch) {} }
        let usual = play(try await bed(file, SpatialTests.map, SpatialTaste(way: .placed)), through: [part]), bed = try await bed(file, SpatialTests.map, SpatialTaste(way: .placed))
        let late = block >= bed.leadsForTesting[0] ? 0 : bed.leadsForTesting[0] + block, out = play(bed, through: [part], block: block)
        for channel in 0..<Self.channels { #expect(zip(out[channel], usual[channel]).dropFirst(late).allSatisfy { abs($0 - $1) < 1e-5 }, "第 \(channel) 路") }
    }

    /// 走一遍系统自己的处理环节：读出来的六路和直接算的一样
    @Test func theSystemDeliversTheSixChannels() async throws {
        let scratch = Scratch(), file = try SpatialTests.song(in: scratch.folder), taste = SpatialTaste(way: .placed)
        defer { withExtendedLifetime(scratch) {} }
        let bed = try await bed(file, SpatialTests.map, taste), saved = scratch.folder.appending(path: "bed.caf")
        try #require(try await bed.dataForTesting(at: 0, count: .max)).write(to: saved)
        let asset = AVURLAsset(url: saved), track = try #require(try await asset.loadTracks(withMediaType: .audio).first), reader = try AVAssetReader(asset: asset)
        #expect(track.trackID == SpatialBed.trackID)
        var layout = AudioChannelLayout()
        layout.mChannelLayoutTag = kAudioChannelLayoutTag_MPEG_5_1_A
        let output = AVAssetReaderAudioMixOutput(audioTracks: [track], audioSettings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVLinearPCMBitDepthKey: 32, AVLinearPCMIsFloatKey: true, AVLinearPCMIsNonInterleaved: false, AVLinearPCMIsBigEndianKey: false,
            AVSampleRateKey: Self.rate, AVNumberOfChannelsKey: Self.channels, AVChannelLayoutKey: Data(bytes: &layout, count: MemoryLayout<AudioChannelLayout>.size)
        ])
        let feed = VocalFeed(target: VocalTarget()), values = SoundTarget()
        output.audioMix = SoundTap.makeMix(for: SpatialBed.trackID, target: values, origin: .other, vocals: feed, pulse: SoundPulse(), ear: SoundEar(), shiftsPitch: false, prior: NeriLoudness(), spatial: .bed(bed)) { _ in }
        reader.add(output)
        #expect(reader.startReading())
        var heard = [[Float]](repeating: [], count: Self.channels)
        while let buffer = output.copyNextSampleBuffer() {
            let data = try #require(CMSampleBufferGetDataBuffer(buffer)), count = CMBlockBufferGetDataLength(data)
            var samples = [Float](repeating: 0, count: count / 4)
            CMBlockBufferCopyDataBytes(data, atOffset: 0, dataLength: count, destination: &samples)
            for (index, sample) in samples.enumerated() { heard[index % Self.channels].append(sample) }
        }
        #expect(reader.status == .completed && abs(heard[0].count - Self.frames) < 4_096)
        let direct = play(try await self.bed(file, SpatialTests.map, taste), through: [0..<Self.frames])
        for channel in 0..<Self.channels where channel != Speaker.low {
            let middle = 8_192..<Self.frames - 8_192, apart = difference(heard[channel][middle], direct[channel][middle])
            #expect(apart < -60, "第 \(channel) 路差 \(apart) dB")
        }
    }

    /// 打不开的文件只说一次用不了；只是网络断了的不算，由播放器照常报错
    @Test func anUnreadableSongIsRefusedOnce() async throws {
        let scratch = Scratch(), file = scratch.folder.appending(path: "broken.mp3"), notes = Notes()
        defer { withExtendedLifetime(scratch) {} }
        try Data(count: 4_096).write(to: file)
        let bed = try await bed(file, notes: notes)
        #expect(try await bed.dataForTesting(at: 0, count: 10) == nil)
        #expect(notes.unfit == 1)
    }
}
