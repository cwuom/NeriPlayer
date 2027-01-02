import AudioToolbox
import Foundation

/// 系统在边下边放的 FLAC 里跳转时，按开头几帧的平均大小去估位置，常常落在几十秒以外，
/// 报出来的时间却还是要去的那一刻：进度、歌词和分离好的人声全都对不上。文件里自带的定位表它也不看。
///
/// 这里把它说成一份没压缩过的声音，每一秒都一样长，跳到哪里不用估。放到哪一帧才解哪一帧，
/// 声音一位不差，缓存里存的仍是平台给的原样。只在一条队列上用
nonisolated final class FlacAudio {
    enum Reading {
        case ready(FlacAudio)
        /// 开头这么多字节还不够看，至少要到这里
        case needs(Int64)
        /// 不是 FLAC，或者写法少见，照原样交给系统
        case unsupported
    }

    enum Place: Equatable {
        case found(Range<Int64>)
        /// 要先有这一段才找得到。`isGuess` 表示只是去看一眼附近是第几帧，找到以后接着用的多半在别处
        case needs(Range<Int64>, isGuess: Bool)
    }

    let sampleRate: Int
    let channels: Int
    let bits: Int
    /// 每一帧解出来有多少个采样，最后一帧可以少一些
    let blockFrames: Int
    /// 整首歌一共多少个采样
    let sampleCount: Int
    /// 说给播放器听的文件头，后面紧跟着声音
    let header: Data

    /// 每一帧从原文件哪里开始，还不知道的是 -1。最后多记一个文件结尾
    private var places: [Int64]
    /// 声音完了还能跟着好几兆的封面。看过却没有一帧的地方，先当作声音到不了那里
    private var reach = Int64.max
    /// 压得再差，一帧也不会比原始的声音长多少
    private let longest: Int64
    private let decoder: Decoder
    /// 有的位置是文件自带的定位表里写的，还没核对过
    private var trustsTable = false
    private var last: (block: Int, sound: Data)?

    var blockCount: Int { places.count - 1 }
    var bytesPerFrame: Int { channels * bits / 8 }
    var blockBytes: Int { blockFrames * bytesPerFrame }
    var length: Int64 { Int64(header.count) + Int64(sampleCount) * Int64(bytesPerFrame) }

    // MARK: 读懂开头

    /// 第一帧的开头最多这么长：四个字节的格式、帧号、采样数、采样率和校验
    private static let longestMark = 10

    /// 长度是服务器报的，不能全信。比这还大的不会是一首歌，而且下面算位置时会越界
    private static let largestFile: Int64 = 1 << 40
    /// 一共有多少帧是文件里写的，也不能全信：每帧都要记一个位置，乱写的能把内存占满。这么多已经够放二十几个小时
    private static let mostBlocks = 1 << 20

    static func read(_ head: Data, fileLength: Int64) -> Reading {
        guard fileLength < largestFile else { return .unsupported }
        let head = Data(head)
        guard head.count >= 4 else { return fileLength < 4 ? .unsupported : .needs(4) }
        guard head.starts(with: Data("fLaC".utf8)) else { return .unsupported }
        var offset = 4, about: Data?, points: [(sample: UInt64, offset: UInt64)] = [], isLast = false
        while !isLast {
            guard offset + 4 <= head.count else { return Int64(offset + 4) > fileLength ? .unsupported : .needs(Int64(offset + 4)) }
            let kind = head[offset] & 0x7F, size = Int(head.big(at: offset + 1, bytes: 3)), end = offset + 4 + size
            isLast = head[offset] & 0x80 != 0
            guard kind != 0x7F, Int64(end) < fileLength else { return .unsupported }
            // 封面可能有好几兆，跳过去就行，不过声音在它后面，总归要下到那里
            if end > head.count { return .needs(Int64(end)) }
            if kind == 0 { about = Data(head[offset + 4..<end]) }
            if kind == 3 {
                points = stride(from: offset + 4, to: end - 17, by: 18).map { (head.big(at: $0, bytes: 8), head.big(at: $0 + 8, bytes: 8)) }
            }
            offset = end
        }
        // 第一帧也要认得出来。有的文件说明里写着每帧一样长，帧上记的却是第几个采样，按第几帧去找会整首没有声音
        guard Int64(offset + longestMark) <= fileLength else { return .unsupported }
        guard offset + longestMark <= head.count else { return .needs(Int64(offset + longestMark)) }
        guard let about, let audio = FlacAudio(about, points, start: Int64(offset), fileLength: fileLength), block(in: head[offset...], at: 0, like: audio) == 0 else { return .unsupported }
        return .ready(audio)
    }

    private init?(_ about: Data, _ points: [(sample: UInt64, offset: UInt64)], start: Int64, fileLength: Int64) {
        guard about.count >= 34 else { return nil }
        let smallest = Int(about.big(at: 0, bytes: 2)), numbers = about.big(at: 10, bytes: 8)
        blockFrames = Int(about.big(at: 2, bytes: 2))
        sampleRate = Int(numbers >> 44)
        channels = Int(numbers >> 41 & 7) + 1
        bits = Int(numbers >> 36 & 31) + 1
        sampleCount = Int(numbers & 0xF_FFFF_FFFF)
        // 每一帧长短不一的算不出第几帧是第几秒；没写总长的多半是边转码边发
        guard blockFrames >= 16, smallest == blockFrames, sampleCount > 0, sampleRate > 0, channels <= 2, bits == 16 || bits == 24 else { return nil }
        let count = (sampleCount + blockFrames - 1) / blockFrames
        longest = Int64(blockFrames * channels * bits / 8 + 64)
        // 一帧再短也有十个字节，装不下那么多的话总长是乱写的，照着放后面全是静音
        guard count <= Self.mostBlocks, start < fileLength, Int64(count) * 10 <= fileLength - start, let decoder = Decoder(about.prefix(34), rate: sampleRate, channels: channels, bits: bits, blockFrames: blockFrames) else { return nil }
        self.decoder = decoder
        places = [Int64](repeating: -1, count: count + 1)
        for point in points where point.sample % UInt64(blockFrames) == 0 && point.sample / UInt64(blockFrames) < count && point.offset < UInt64(fileLength - start) {
            places[Int(point.sample) / blockFrames] = start + Int64(point.offset)
            trustsTable = true
        }
        places[0] = start
        places[count] = fileLength
        header = Self.header(rate: sampleRate, channels: channels, bits: bits, bytes: sampleCount * channels * bits / 8)
    }

    private static func header(rate: Int, channels: Int, bits: Int, bytes: Int) -> Data {
        func big<T: FixedWidthInteger>(_ value: T) -> Data { withUnsafeBytes(of: value.bigEndian) { Data($0) } }
        // 2 是低位在前的整数
        let format = big(Double(rate).bitPattern) + Data("lpcm".utf8) + big(UInt32(2)) + big(UInt32(channels * bits / 8)) + big(UInt32(1)) + big(UInt32(channels)) + big(UInt32(bits))
        return Data("caff".utf8) + big(UInt32(0x10000)) + Data("desc".utf8) + big(Int64(format.count)) + format + Data("data".utf8) + big(Int64(bytes + 4)) + big(UInt32(0))
    }

    // MARK: 找一帧

    /// 第 `block` 帧在原文件哪里。`ready` 说从某处起连着下到了哪里，`read` 读不到时返回空
    func place(of block: Int, ready: (Int64) -> Int64, read: (_ at: Int64, _ count: Int) -> Data?) -> Place {
        var guesses = 0
        while true {
            if places[block] >= 0, places[block + 1] >= 0 {
                let start = places[block], end = places[block + 1], widest = start + 2 * longest + 32
                if start <= end, end <= widest { return .found(start..<end) }
                // 后一帧不会在前一帧前面，一帧也不会这么长。是定位表写错了就自己重新找
                if block + 1 < blockCount, distrustTable() { continue }
                // 不是的话，要么后面坏了一截，要么声音完了还跟着歌曲信息和封面。这一帧只在开头那一点里
                return .found(start..<max(start, min(end, widest)))
            }
            var low = block, high = block + 1
            while places[low] < 0 { low -= 1 }
            while places[high] < 0 { high += 1 }
            let from = places[low]
            // 数过了那里，说明只是中间坏了一截
            if from >= reach { reach = .max }
            let limit = min(places[high], reach), gap = limit - from
            // 离得远就先跳过去看一眼那里是第几帧，近了再一帧一帧数过去
            if low < block, gap > max(384 << 10, 4 * longest), guesses < 40 {
                guesses += 1
                // 估得准的话两三次就到。估不准时折半，不会一直绕
                let share = guesses > 6 || reach < .max ? 0.5 : Double(block - low) / Double(high - low)
                let middle = min(limit - 2 * longest, max(from + longest, from + Int64(Double(gap) * share) - longest))
                let window = middle..<min(limit, middle + 2 * longest + 32)
                let end = min(window.upperBound, ready(window.lowerBound))
                if let data = self.read(window, upTo: end, read), let found = next(in: data, where: { $0 > low && $0 < high }) {
                    places[found.block] = window.lowerBound + Int64(found.at)
                    continue
                }
                if end < window.upperBound { return .needs(end..<window.upperBound, isGuess: true) }
                reach = window.lowerBound
                continue
            }
            if let missing = count(from: low, ready: ready, read: read) { return .needs(missing, isGuess: false) }
        }
    }

    /// 从已经知道的一帧往后数，下到哪里数到哪里。一帧都没数出来时返回还缺哪一段
    private func count(from low: Int, ready: (Int64) -> Int64, read: (_ at: Int64, _ count: Int) -> Data?) -> Range<Int64>? {
        let start = places[low], fileEnd = places[blockCount], window = start..<min(fileEnd, start + 256 << 10 + 2 * longest)
        let end = min(window.upperBound, ready(start))
        guard end > start, let data = self.read(window, upTo: end, read) else { return start..<min(fileEnd, start + 2 * longest) }
        // 定位表指错了地方，这一格不能用，从更前面数起
        if low > 0, end - start >= 32 || end == fileEnd, Self.block(in: data, at: 0, like: self) != low {
            places[low] = -1
            return nil
        }
        var block = low, at = 0
        while block + 1 < blockCount {
            guard let found = next(in: data, from: at + 8, where: { $0 == block + 1 }) else { break }
            (block, at) = (block + 1, found.at)
            places[block] = start + Int64(at)
        }
        if block > low || block + 1 == blockCount { return nil }
        let needed = min(fileEnd, start + 2 * longest + 32)
        if end < needed { return end..<needed }
        return skipDamage(after: low, ready: ready, read: read)
    }

    /// 中间坏了一截，往后找到认得出来的那一帧为止，缺的几帧没有声音。下到的这些里还没有时返回还缺哪一段
    private func skipDamage(after low: Int, ready: (Int64) -> Int64, read: (_ at: Int64, _ count: Int) -> Data?) -> Range<Int64>? {
        let high = places[(low + 1)...].firstIndex { $0 >= 0 } ?? blockCount
        let start = places[low], limit = places[high]
        var from = min(limit, start + 8), later = (block: high, at: limit)
        while from < limit {
            let end = min(limit, from + 256 << 10, ready(from))
            // 一帧的开头可能正好被切成两半，所以每段多看一点前面的
            guard end == limit || end - from > 32 else { return end..<min(limit, end + max(2 * longest + 32, end - start)) }
            guard let data = read(from, Int(end - from)) else { return from..<min(limit, from + 2 * longest + 32) }
            if let found = next(in: data, where: { $0 > low && $0 < high }) {
                later = (found.block, from + Int64(found.at))
                break
            }
            if end == limit { break }
            from = end - 32
        }
        for block in low + 1..<later.block { places[block] = later.at }
        places[later.block] = later.at
        return nil
    }

    private func read(_ window: Range<Int64>, upTo end: Int64, _ read: (_ at: Int64, _ count: Int) -> Data?) -> Data? {
        end > window.lowerBound ? read(window.lowerBound, Int(end - window.lowerBound)) : nil
    }

    private func next(in data: Data, from start: Int = 0, where isWanted: (Int) -> Bool) -> (block: Int, at: Int)? {
        data.withUnsafeBytes { bytes in
            var at = start
            while at + 6 < bytes.count {
                guard let mark = memchr(bytes.baseAddress! + at, 0xFF, bytes.count - at - 6) else { return nil }
                at = UnsafeRawPointer(mark) - bytes.baseAddress!
                if bytes[at + 1] == 0xF8, let block = Self.block(in: bytes, at: at, like: self), isWanted(block) { return (block, at) }
                at += 1
            }
            return nil
        }
    }

    private static func block(in data: Data, at offset: Int, like audio: FlacAudio) -> Int? {
        data.withUnsafeBytes { block(in: $0, at: offset, like: audio) }
    }

    /// 这里是不是一帧的开头，是的话返回第几帧。声音里也会碰巧出现同样的几个字节，所以每一项都要对得上
    private static func block(in bytes: UnsafeRawBufferPointer, at offset: Int, like audio: FlacAudio) -> Int? {
        guard offset + 6 <= bytes.count, bytes[offset] == 0xFF, bytes[offset + 1] == 0xF8 else { return nil }
        let size = Int(bytes[offset + 2] >> 4), rate = Int(bytes[offset + 2] & 15), layout = Int(bytes[offset + 3] >> 4), depth = Int(bytes[offset + 3] >> 1 & 7)
        guard size > 0, rate != 15, bytes[offset + 3] & 1 == 0, depth == 0 || depth == (audio.bits == 16 ? 4 : 6),
              audio.channels == 2 ? layout == 1 || (8...10).contains(layout) : layout == 0 else { return nil }
        // 第几帧，写法和 UTF-8 一样
        let lead = bytes[offset + 4], extra = lead < 0x80 ? 0 : (~lead).leadingZeroBitCount - 1
        guard extra == 0 && lead < 0x80 || (1...5).contains(extra), offset + 5 + extra + 5 <= bytes.count else { return nil }
        var number = extra == 0 ? Int(lead) : Int(lead) & (0x3F >> extra), at = offset + 5
        for _ in 0..<extra {
            guard bytes[at] & 0xC0 == 0x80 else { return nil }
            number = number << 6 | Int(bytes[at] & 0x3F)
            at += 1
        }
        var frames = size == 1 ? 192 : size <= 5 ? 576 << (size - 2) : size >= 8 ? 256 << (size - 8) : 0
        if size == 6 || size == 7 {
            frames = (size == 6 ? Int(bytes[at]) : Int(bytes[at]) << 8 | Int(bytes[at + 1])) + 1
            at += size - 5
        }
        at += rate == 12 ? 1 : rate > 12 ? 2 : 0
        guard number < audio.blockCount, frames == audio.frames(in: number), at < bytes.count else { return nil }
        var check: UInt8 = 0
        for index in offset..<at {
            check ^= bytes[index]
            for _ in 0..<8 { check = check & 0x80 != 0 ? check << 1 ^ 7 : check << 1 }
        }
        return check == bytes[at] ? number : nil
    }

    // MARK: 解一帧

    func frames(in block: Int) -> Int { block == blockCount - 1 ? sampleCount - block * blockFrames : blockFrames }

    /// 解出第 `block` 帧。坏掉的一帧没有声音，时间照样对得上。返回空表示位置找错了，要再找一次
    func sound(of block: Int, _ raw: Data) -> Data? {
        if let last, last.block == block { return last.sound }
        let count = frames(in: block)
        var known: Data?
        if Self.block(in: raw, at: 0, like: self) == block {
            known = decoder.decode(raw, frames: count) ?? Self.ends(of: raw).lazy.compactMap { [decoder] in decoder.decode(raw.prefix($0), frames: count) }.first
        }
        // 多半是定位表写错了
        if known == nil, distrustTable() { return nil }
        let sound = known ?? Data(count: count * bytesPerFrame)
        last = (block, sound)
        return sound
    }

    /// 后面坏了一截，或者声音完了还跟着歌曲信息和封面时，连着它们一起是解不出来的。
    /// 每一帧最后两个字节是校验，从头算到真正的结尾正好是零。碰巧也是零的很少，前几个里就有
    private static func ends(of raw: Data) -> [Int] {
        var check: UInt16 = 0, ends: [Int] = []
        for (index, byte) in raw.enumerated() where ends.count < 8 {
            check ^= UInt16(byte) << 8
            for _ in 0..<8 { check = check & 0x8000 != 0 ? check << 1 ^ 0x8005 : check << 1 }
            if check == 0, index > 8 { ends.append(index + 1) }
        }
        return ends
    }

    /// 不再信文件自带的定位表，已经找到的也不要了，全部自己找。早就不信了的话返回 false
    private func distrustTable() -> Bool {
        guard trustsTable else { return false }
        trustsTable = false
        for index in 1..<blockCount { places[index] = -1 }
        return true
    }

    /// 播放器读到 `position` 之前，原文件要下载到哪里
    func fileEnd(for position: Int64) -> Int64 {
        let block = Int(max(0, position - Int64(header.count) - 1)) / blockBytes
        return places[min(blockCount, block + 1)...].first { $0 >= 0 } ?? places[blockCount]
    }

    /// `position` 所在的一帧之前，最近的一个已经知道的位置
    func fileStart(for position: Int64) -> Int64 {
        let block = Int(max(0, position - Int64(header.count))) / blockBytes
        return places[...min(blockCount - 1, block)].last { $0 >= 0 } ?? places[0]
    }

    private final class Decoder {
        private struct Source {
            var bytes: UnsafeMutableRawPointer
            var size: UInt32
            var note: AudioStreamPacketDescription
        }

        private var converter: AudioConverterRef?
        private let channels: Int
        private let bytesPerFrame: Int
        private var packet: UnsafeMutableRawBufferPointer

        init?(_ about: Data, rate: Int, channels: Int, bits: Int, blockFrames: Int) {
            self.channels = channels
            bytesPerFrame = channels * bits / 8
            packet = .allocate(byteCount: blockFrames * bytesPerFrame + 64, alignment: 16)
            // 标记里写的是原始位深：1 是 16 位，3 是 24 位
            var from = AudioStreamBasicDescription(
                mSampleRate: Double(rate), mFormatID: kAudioFormatFLAC, mFormatFlags: bits == 16 ? 1 : 3, mBytesPerPacket: 0,
                mFramesPerPacket: UInt32(blockFrames), mBytesPerFrame: 0, mChannelsPerFrame: UInt32(channels), mBitsPerChannel: 0, mReserved: 0
            )
            var to = AudioStreamBasicDescription(
                mSampleRate: Double(rate), mFormatID: kAudioFormatLinearPCM, mFormatFlags: kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked,
                mBytesPerPacket: UInt32(bytesPerFrame), mFramesPerPacket: 1, mBytesPerFrame: UInt32(bytesPerFrame), mChannelsPerFrame: UInt32(channels),
                mBitsPerChannel: UInt32(bits), mReserved: 0
            )
            guard AudioConverterNew(&from, &to, &converter) == noErr, let converter else { return nil }
            let cookie = [UInt8]([0, 0, 0, 0x32]) + Array("dfLa".utf8) + [0, 0, 0, 0, 0x80, 0, 0, 0x22] + Array(about)
            guard AudioConverterSetProperty(converter, kAudioConverterDecompressionMagicCookie, UInt32(cookie.count), cookie) == noErr else { return nil }
        }

        deinit {
            if let converter { AudioConverterDispose(converter) }
            packet.deallocate()
        }

        func decode(_ raw: Data, frames: Int) -> Data? {
            guard let converter, !raw.isEmpty, raw.count <= 1 << 22 else { return nil }
            if raw.count > packet.count {
                packet.deallocate()
                packet = .allocate(byteCount: raw.count, alignment: 16)
            }
            raw.copyBytes(to: packet)
            AudioConverterReset(converter)
            var sound = Data(count: frames * bytesPerFrame), made = UInt32(frames)
            var source = Source(bytes: packet.baseAddress!, size: UInt32(raw.count), note: .init(mStartOffset: 0, mVariableFramesInPacket: 0, mDataByteSize: UInt32(raw.count)))
            let status = sound.withUnsafeMutableBytes { target in
                withUnsafeMutablePointer(to: &source) { source in
                    var list = AudioBufferList(mNumberBuffers: 1, mBuffers: .init(mNumberChannels: UInt32(channels), mDataByteSize: UInt32(target.count), mData: target.baseAddress))
                    return AudioConverterFillComplexBuffer(converter, { _, count, list, notes, source in
                        let source = source!.assumingMemoryBound(to: Source.self)
                        guard source.pointee.size > 0 else {
                            count.pointee = 0
                            return noErr
                        }
                        count.pointee = 1
                        list.pointee.mBuffers.mData = source.pointee.bytes
                        list.pointee.mBuffers.mDataByteSize = source.pointee.size
                        source.pointee.size = 0
                        if let notes { withUnsafeMutablePointer(to: &source.pointee.note) { notes.pointee = $0 } }
                        return noErr
                    }, source, &made, &list, nil)
                }
            }
            return status == noErr && made == UInt32(frames) ? sound : nil
        }
    }
}

nonisolated private extension Data {
    /// 高位在前的整数。调用的地方保证没有越界
    func big(at offset: Int, bytes: Int) -> UInt64 { self[startIndex + offset..<startIndex + offset + bytes].reduce(0) { $0 << 8 | UInt64($1) } }
}
