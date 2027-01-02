import AVFoundation
import Testing
@testable import NeriPlayer

/// 边下边放的 FLAC 跳到哪里都要准：系统自己估位置会差几十秒，歌词和分离好的人声就全错开了
@Suite(.serialized)
struct FlacAudioTests {
    private nonisolated static let rate = 44_100, seconds = 60
    private let scratch = Scratch()

    /// 前三分之一很安静、压得很小，后面是响的。按开头估的话，越往后错得越多
    private func song(bits: Int = 16, channels: Int = 2) throws -> (flac: Data, sound: [Float]) {
        let url = scratch.folder.appending(path: "song-\(bits)-\(channels).flac"), frames = Self.rate * Self.seconds
        var state: UInt32 = 1
        var sound = (0..<frames * channels).map { index in
            state = state &* 1_664_525 &+ 1_013_904_223
            // 只留高十二位，两种位深都能一位不差地存下来
            return Float(Int32(bitPattern: state) >> 20) / 4096 * (index < frames * channels / 3 ? 1.0 / 8 : 1)
        }
        // 标记里写的是位深：1 是 16 位，3 是 24 位。AVAudioFile 不管怎么设都写成 24 位
        var format = AudioStreamBasicDescription(
            mSampleRate: Double(Self.rate), mFormatID: kAudioFormatFLAC, mFormatFlags: bits == 16 ? 1 : 3, mBytesPerPacket: 0, mFramesPerPacket: 0, mBytesPerFrame: 0,
            mChannelsPerFrame: UInt32(channels), mBitsPerChannel: 0, mReserved: 0
        )
        var plain = AudioStreamBasicDescription(
            mSampleRate: Double(Self.rate), mFormatID: kAudioFormatLinearPCM, mFormatFlags: kAudioFormatFlagIsFloat | kAudioFormatFlagIsPacked, mBytesPerPacket: UInt32(4 * channels),
            mFramesPerPacket: 1, mBytesPerFrame: UInt32(4 * channels), mChannelsPerFrame: UInt32(channels), mBitsPerChannel: 32, mReserved: 0
        )
        var file: ExtAudioFileRef?
        #expect(ExtAudioFileCreateWithURL(url as CFURL, kAudioFileFLACType, &format, nil, AudioFileFlags.eraseFile.rawValue, &file) == noErr)
        let output = try #require(file)
        #expect(ExtAudioFileSetProperty(output, kExtAudioFileProperty_ClientDataFormat, UInt32(MemoryLayout.size(ofValue: plain)), &plain) == noErr)
        sound.withUnsafeMutableBytes { bytes in
            var list = AudioBufferList(mNumberBuffers: 1, mBuffers: .init(mNumberChannels: UInt32(channels), mDataByteSize: UInt32(bytes.count), mData: bytes.baseAddress))
            #expect(ExtAudioFileWrite(output, UInt32(frames), &list) == noErr)
        }
        ExtAudioFileDispose(output)
        return (try Data(contentsOf: url), sound)
    }

    private func reading(_ data: Data) throws -> FlacAudio {
        var have = 4
        while true {
            switch FlacAudio.read(data.prefix(have), fileLength: Int64(data.count)) {
            case .ready(let audio): return audio
            case .needs(let end):
                #expect(end > Int64(have))
                have = Int(end)
            case .unsupported: throw StreamError.damaged
            }
        }
    }

    /// 像只下载了几段那样去找一帧，返回解出来的声音和一共要了几次。`ahead` 是不用猜的地方一次至少要多少
    private func fetch(_ block: Int, _ audio: FlacAudio, _ data: Data, _ have: inout IndexSet, ahead: Int = 0) -> (sound: Data, asks: Int) {
        var asks = 0
        while true {
            let known = have
            func ready(_ from: Int64) -> Int64 { known.rangeView.first { $0.contains(Int(from)) }.map { Int64($0.upperBound) } ?? from }
            switch audio.place(of: block, ready: ready, read: { Data(data[Int($0)..<Int($0) + $1]) }) {
            case .needs(let range, let isGuess):
                #expect(!range.isEmpty && ready(range.lowerBound) == range.lowerBound)
                have.insert(integersIn: Int(range.lowerBound)..<(isGuess ? Int(range.upperBound) : min(data.count, max(Int(range.upperBound), Int(range.lowerBound) + ahead))))
                asks += 1
            case .found(let range):
                #expect(ready(range.lowerBound) >= range.lowerBound)
                // 照着这一段去等、去读，写错的定位表不能让它变成整个文件
                #expect(range.count <= 2 * audio.blockBytes + 256)
                if let sound = audio.sound(of: block, Data(data[Int(range.lowerBound)..<Int(range.upperBound)])) { return (sound, asks) }
            }
        }
    }

    private func wanted(_ sound: [Float], _ audio: FlacAudio, _ block: Int) -> Data {
        let from = block * audio.blockFrames * audio.channels, part = sound[from..<from + audio.frames(in: block) * audio.channels]
        return part.reduce(into: Data()) { data, value in
            if audio.bits == 16 { withUnsafeBytes(of: Int16(value * 32_768).littleEndian) { data.append(contentsOf: $0) } }
            else { withUnsafeBytes(of: Int32(value * 8_388_608).littleEndian) { data.append(contentsOf: $0.prefix(3)) } }
        }
    }

    @Test(arguments: [(16, 2), (24, 2), (16, 1)]) func everyFrameIsExact(bits: Int, channels: Int) throws {
        let (data, sound) = try song(bits: bits, channels: channels), audio = try reading(data)
        #expect(audio.bits == bits && audio.channels == channels && audio.sampleRate == Self.rate)
        #expect(audio.sampleCount == Self.rate * Self.seconds)
        #expect(audio.length == Int64(audio.header.count + audio.sampleCount * audio.bytesPerFrame))
        var have = IndexSet(), most = 0
        for block in [audio.blockCount - 1, audio.blockCount / 2, audio.blockCount / 5, 0, audio.blockCount * 4 / 5, 1] {
            let (made, asks) = fetch(block, audio, data, &have)
            #expect(made == wanted(sound, audio, block))
            most = max(most, asks)
        }
        // 跳过去要快：来回几趟、只下一点点
        #expect(most <= 12)
        #expect(have.count < data.count / 2)
        for block in stride(from: 0, to: audio.blockCount, by: 7) { #expect(fetch(block, audio, data, &have).sound == wanted(sound, audio, block)) }
    }

    /// 在文件开头插一张定位表，每 `step` 帧一格。`shift` 不为零时写的是错的位置
    private func tabled(_ data: Data, _ audio: FlacAudio, step: Int = 20, shift: (Int) -> Int64) -> Data {
        var all = IndexSet(integersIn: 0..<data.count), table = Data()
        for block in stride(from: 0, to: audio.blockCount, by: step) {
            _ = fetch(block, audio, data, &all)
            guard case .found(let range) = audio.place(of: block, ready: { _ in Int64(data.count) }, read: { Data(data[Int($0)..<Int($0) + $1]) }) else { continue }
            let start = audio.fileStart(for: 0)
            for value in [UInt64(block * audio.blockFrames), UInt64(max(0, range.lowerBound - start + (block > 0 ? shift(block) : 0)))] { withUnsafeBytes(of: value.bigEndian) { table.append(contentsOf: $0) } }
            withUnsafeBytes(of: UInt16(audio.blockFrames).bigEndian) { table.append(contentsOf: $0) }
        }
        let size = withUnsafeBytes(of: UInt32(table.count).bigEndian) { Data($0.suffix(3)) }
        // 紧跟在第一块说明后面
        return data.prefix(42).enumerated().reduce(into: Data()) { $0.append($1.offset == 4 ? $1.element & 0x7F : $1.element) } + [data[4] & 0x80 | 3] + size + table + data[42...]
    }

    @Test(arguments: [0, 5_000, -777] as [Int64]) func aWrongTableIsNotTrusted(shift: Int64) throws {
        let (data, sound) = try song(), marked = tabled(data, try reading(data)) { _ in shift }, audio = try reading(marked)
        var have = IndexSet()
        for block in [audio.blockCount * 3 / 4, 40, audio.blockCount / 3, 41, 0] { #expect(fetch(block, audio, marked, &have).sound == wanted(sound, audio, block)) }
    }

    /// 表里后一帧写在前一帧前面的，不能照着去取，更不能闪退
    @Test(arguments: [20, 2, 59]) func aTableOutOfOrderIsNotTrusted(first: Int) throws {
        let (data, sound) = try song(), whole = try reading(data)
        for marked in [tabled(data, whole, step: 1) { $0 % 2 == 0 ? 60_000 : 0 }, tabled(data, whole) { _ in -40_000 }] {
            let audio = try reading(marked)
            var have = IndexSet()
            for block in [first, audio.blockCount / 2, 0, audio.blockCount - 1] { #expect(fetch(block, audio, marked, &have).sound == wanted(sound, audio, block)) }
        }
    }

    /// 只有一格写错，指到了文件末尾。放前一帧时不能去等整个文件
    @Test func aWrongEntryDoesNotAskForTheWholeFile() throws {
        let (data, sound) = try song(), whole = try reading(data)
        let marked = tabled(data, whole, step: 1) { $0 == 1 ? Int64(data.count) - 60_000 : 0 }, audio = try reading(marked)
        var have = IndexSet()
        for block in 0..<4 { #expect(fetch(block, audio, marked, &have).sound == wanted(sound, audio, block)) }
        #expect(have.count < 2 << 20)
    }

    /// 有的文件最后跟着歌曲信息和封面，能有好几兆，不能算进最后一帧，也不能怪定位表
    @Test func whatFollowsTheSoundIsLeftOut() throws {
        let (data, sound) = try song(), whole = try reading(data), plain = tabled(data, whole) { _ in 0 }
        for tail in [Data("TAG".utf8) + Data(count: 125), Data((0..<5 << 20).map { UInt8(truncatingIfNeeded: $0 &* 31 ^ $0 >> 7) })] {
            let marked = plain + tail, audio = try reading(marked), middle = audio.blockCount / 2 / 20 * 20
            var have = IndexSet()
            #expect(fetch(audio.blockCount - 1, audio, marked, &have).sound == wanted(sound, audio, audio.blockCount - 1))
            let (made, asks) = fetch(middle, audio, marked, &have)
            #expect(made == wanted(sound, audio, middle) && asks <= 2)
        }
    }

    /// 没有定位表、最后又跟着很大的封面：估的地方落在封面里，也不能从头下一遍
    @Test(arguments: [16, 24]) func aBigTailIsNotTakenForSound(bits: Int) throws {
        let (data, sound) = try song(bits: bits), marked = data + Data((0..<6 << 20).map { UInt8(truncatingIfNeeded: $0 &* 31 ^ $0 >> 7) })
        for back in [1, 40, 300] {
            let audio = try reading(marked), block = audio.blockCount - back
            var have = IndexSet()
            // `StreamLoader` 也是一次至少要两兆
            let (made, asks) = fetch(block, audio, marked, &have, ahead: 2 << 20)
            #expect(made == wanted(sound, audio, block))
            #expect(asks <= 12 && have.count < marked.count / 2, "\(asks) 次，\(have.count) / \(marked.count)")
        }
    }

    /// 坏了一截的，坏的地方没有声音，别的地方照样准
    @Test func aDamagedPartStaysSilent() throws {
        var (data, _) = try song()
        let sound = try song().sound, whole = try reading(data)
        guard case .found(let range) = whole.place(of: 200, ready: { _ in Int64(data.count) }, read: { Data(data[Int($0)..<Int($0) + $1]) }) else { throw StreamError.damaged }
        data.replaceSubrange(Int(range.lowerBound)..<Int(range.upperBound), with: Data(count: range.count))
        let audio = try reading(data)
        var have = IndexSet(integersIn: 0..<data.count)
        for block in [198, 199, 201, 250, audio.blockCount - 1] { #expect(fetch(block, audio, data, &have).sound == wanted(sound, audio, block)) }
        #expect(fetch(200, audio, data, &have).sound == Data(count: audio.blockBytes))
    }

    /// 边下边放时坏掉的一段比已经下到的还长，后面没坏的照样要有声音
    @Test func aLongDamagedPartDoesNotSilenceTheRest() throws {
        var (data, sound) = try song()
        let whole = try reading(data)
        func place(_ block: Int) throws -> Range<Int64> {
            guard case .found(let range) = whole.place(of: block, ready: { _ in Int64(data.count) }, read: { Data(data[Int($0)..<Int($0) + $1]) }) else { throw StreamError.damaged }
            return range
        }
        let damaged = Int(try place(300).lowerBound)..<Int(try place(360).lowerBound)
        data.replaceSubrange(damaged, with: Data(count: damaged.count))
        let audio = try reading(data)
        var have = IndexSet()
        for block in [290, 298, 299, 300, 330] { _ = fetch(block, audio, data, &have) }
        for block in [298, 360, 361, 400, audio.blockCount - 1, 100] { #expect(fetch(block, audio, data, &have).sound == wanted(sound, audio, block)) }
        #expect(fetch(330, audio, data, &have).sound == Data(count: audio.blockBytes))
    }

    @Test func leavesOtherFilesAlone() throws {
        let (data, _) = try song()
        func isRefused(_ data: Data, length: Int64? = nil) -> Bool { if case .unsupported = FlacAudio.read(data, fileLength: length ?? Int64(data.count)) { true } else { false } }
        #expect(isRefused(Data("RIFF".utf8) + data))
        var variable = data
        // 每帧长短不一的
        variable[8] ^= 1
        #expect(isRefused(variable))
        // 说明里写着一样长，帧上记的却是第几个采样。按第几帧去找会整首没有声音
        var counted = data
        let first = Int(try reading(data).fileStart(for: 0))
        #expect(counted[first + 1] == 0xF8)
        counted[first + 1] = 0xF9
        #expect(isRefused(counted))
        // 服务器报的长度和文件里写的总采样数都可能是乱来的，照着算会越界或者占满内存
        #expect(isRefused(data, length: .max - 10))
        var endless = data
        endless.replaceSubrange(21..<26, with: [data[21] | 0x0F, 0xFF, 0xFF, 0xFF, 0xFF])
        #expect(isRefused(endless))
        // 没那么离谱，但这么多帧文件里装不下
        endless.replaceSubrange(21..<26, with: [data[21] & 0xF0, 0x80, 0, 0, 0])
        #expect(!isRefused(endless, length: 1 << 30) && isRefused(endless, length: 1 << 20))
        for _ in 0..<3_000 {
            var broken = data.prefix(20_000)
            for _ in 0..<3 { broken[Int.random(in: 0..<200)] = .random(in: 0...255) }
            if case .ready(let audio) = FlacAudio.read(broken, fileLength: Int64(data.count)) { #expect(audio.length > 0) }
        }
    }

    @MainActor
    private func open(_ data: Data, pace: Int?) async throws -> (server: RangeServer, loader: StreamLoader) {
        let server = try await RangeServer(data, type: "audio/flac", pace: pace)
        let cache = StreamCache(directory: scratch.folder.appending(path: "cache-\(UUID())"), limitBytes: 1 << 30)
        return (server, StreamLoader(source: StreamSource(key: "song", url: server.url, fileExtension: "flac"), cache: cache, network: StreamNetwork(queue: cache.queue, isLocal: true)))
    }

    /// 真的用播放器跳过去，拿它放出来的声音和原曲比。人声就是按这个位置减掉的
    @Test(arguments: [0, 13.37, 41.5]) @MainActor func jumpsLandWhereTheySay(start: Double) async throws {
        let (data, sound) = try song(), (server, loader) = try await open(data, pace: 1 << 20)
        let asset = loader.makeAsset(), track = try #require(try await asset.loadTracks(withMediaType: .audio).first)
        let target = VocalTarget()
        target.set(.init(enabled: true, vocal: 0, accompaniment: 1))
        let feed = VocalFeed(target: target), item = AVPlayerItem(asset: asset), player = AVPlayer(playerItem: item)
        player.isMuted = true
        item.audioMix = SoundTap.makeMix(for: track.trackID, target: SoundTarget(), origin: .other, vocals: feed, pulse: SoundPulse(), ear: SoundEar(), shiftsPitch: false, prior: NeriLoudness()) { _ in }
        if start > 0 { await player.seek(to: CMTime(seconds: start, preferredTimescale: 100_000), toleranceBefore: .zero, toleranceAfter: .zero) }
        player.play()
        var probe: VocalFeed.Probe?
        for _ in 0..<400 where probe == nil {
            try await Task.sleep(for: .milliseconds(25))
            probe = feed.takeProbe()
        }
        let heard = try #require(probe), frame = Int(heard.frame)
        #expect(abs(Double(frame) / Double(Self.rate) - start) < 0.5)
        // 允许换算时间时差一个采样
        #expect([-1, 0, 1].contains { shift in heard.samples.indices.allSatisfy { index in
            let at = (frame + shift + index) * 2
            return at < 0 || abs(sound[at] - heard.samples[index]) < 1e-4
        } })
        #expect(abs(item.duration.seconds - Double(Self.seconds)) < 0.01)
        if start > 40 { #expect(server.sent.withLock { $0 } < data.count * 3 / 4) }
        #expect(loader.details == AudioDetails(codec: "FLAC", sampleRate: 44_100, bits: 16, channels: 2))
        // 无损的开头没有空白，一起听时不能再往前挪
        #expect(await GuessedTrim.length(in: asset) { loader.honorsDelay } == .zero)
        player.replaceCurrentItem(with: nil)
    }

    /// 分离人声那边也直接跳过去，不用等前面下完
    @Test @MainActor func theDecoderJumpsToo() async throws {
        let (data, sound) = try song(), (server, loader) = try await open(data, pace: 4 << 20)
        _ = try await loader.makeAsset().load(.duration)
        let start = Self.rate * 45, count = 20_000
        let part = try await Task.detached {
            var part = [Float](repeating: 0, count: count * 2)
            _ = try part.withUnsafeMutableBufferPointer { try SongDecoder(.stream(loader), rate: Self.rate) { false }.read(from: Int64(start), count: count, into: $0.baseAddress!) }
            return part
        }.value
        #expect(part == Array(sound[start * 2..<(start + count) * 2]))
        #expect(server.sent.withLock { $0 } < data.count * 3 / 4)
    }

    /// 记着有、文件却短了一截：重新下就好。一直读不出来的，试几次就算了，不能一直等
    @Test @MainActor func aBrokenCacheIsFetchedAgain() async throws {
        let (data, sound) = try song(), server = try await RangeServer(data, type: "audio/flac"), folder = scratch.folder.appending(path: "cache"), seconds = 30
        func opened() async throws -> StreamLoader {
            let cache = StreamCache(directory: folder, limitBytes: 1 << 30)
            let loader = StreamLoader(source: StreamSource(key: "song", url: server.url, fileExtension: "flac"), cache: cache, network: StreamNetwork(queue: cache.queue, isLocal: true))
            _ = try await loader.makeAsset().load(.duration)
            return loader
        }
        func listen(_ loader: StreamLoader) async throws -> [Float] {
            let limit = ContinuousClock.now + .seconds(15), count = Self.rate * seconds
            return try await Task.detached {
                var part = [Float](repeating: 0, count: count * 2)
                _ = try part.withUnsafeMutableBufferPointer { try SongDecoder(.stream(loader), rate: Self.rate) { .now > limit }.read(from: 0, count: count, into: $0.baseAddress!) }
                return part
            }.value
        }
        let loader = try await opened(), wanted = Array(sound.prefix(Self.rate * seconds * 2))
        #expect(try await listen(loader) == wanted)
        let files = try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil), file = try #require(files.first { $0.pathExtension == "flac" })
        let asked = server.requests.withLock { $0.count }
        for _ in 0..<3 {
            #expect(truncate(file.path, 200_000) == 0)
            #expect(try await listen(loader) == wanted)
        }
        #expect(truncate(file.path, 200_000) == 0)
        await #expect(throws: SongDecoder.Trouble.unsupported) { try await listen(loader) }
        #expect(server.requests.withLock { $0.count } - asked <= 12)
    }

    /// 封面有两兆，紧跟在第一块说明后面
    private func songWithBigCover() throws -> Data {
        let plain = try song().flac, cover = Data((0..<2 << 20).map { UInt8(truncatingIfNeeded: $0 &* 31 ^ $0 >> 7) })
        var data = Data(plain.prefix(42))
        data[4] &= 0x7F
        data.append(plain[4] & 0x80 | 6)
        data.append(withUnsafeBytes(of: UInt32(cover.count).bigEndian) { Data($0.suffix(3)) })
        data.append(cover)
        data.append(plain[42...])
        return data
    }

    /// 服务器只会从头发整个文件，歌里又带着很大的封面：等它发过封面就好。再去要只会又从头发，要几次都不成，就换回会跳错地方的原样了
    @Test @MainActor func aBigCoverIsWaitedForWhenTheWholeFileIsComing() async throws {
        let (server, loader) = try await open(songWithBigCover(), pace: 8 << 20)
        server.manner.withLock { $0 = .wholeFile }
        let duration = try await loader.makeAsset().load(.duration)
        #expect(abs(duration.seconds - Double(Self.seconds)) < 0.01)
        #expect(loader.unpackedLength != nil)
        #expect(server.requests.withLock { $0.count } == 1)
    }

    /// 上次刚下完开头就断了，这次再打开：开头不用再等，封面还是要等服务器从头发过来
    @Test @MainActor func aBigCoverIsWaitedForWhenOnlyTheStartWasKept() async throws {
        let server = try await RangeServer(songWithBigCover(), type: "audio/flac", pace: 8 << 20)
        let cache = StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 30), network = StreamNetwork(queue: cache.queue, isLocal: true)
        func opened() -> StreamLoader { StreamLoader(source: StreamSource(key: "song", url: server.url, fileExtension: "flac"), cache: cache, network: network) }
        _ = try await opened().open()
        server.manner.withLock { $0 = .wholeFile }
        let loader = opened()
        let duration = try await loader.makeAsset().load(.duration)
        #expect(abs(duration.seconds - Double(Self.seconds)) < 0.01)
        #expect(loader.unpackedLength != nil)
        #expect(server.requests.withLock { $0.count } <= 3)
    }

    /// 听过开头的歌再打开，服务器却总是从头发整个文件：等它发到要的地方，不能一遍遍重来
    @Test @MainActor func aServerWithoutRangesIsNotAskedForever() async throws {
        let (data, _) = try song(), (server, loader) = try await open(data, pace: 6 << 20)
        _ = try await loader.makeAsset().load(.duration)
        server.manner.withLock { $0 = .wholeFile }
        let before = server.requests.withLock { $0.count }
        let player = AVPlayer(playerItem: AVPlayerItem(asset: loader.makeAsset()))
        player.isMuted = true
        await player.seek(to: CMTime(seconds: 40, preferredTimescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero)
        player.play()
        for _ in 0..<400 where player.currentTime().seconds < 40.3 { try await Task.sleep(for: .milliseconds(25)) }
        #expect(player.currentTime().seconds >= 40.3)
        #expect(server.requests.withLock { $0.count } - before <= 8)
        player.replaceCurrentItem(with: nil)
    }
}
