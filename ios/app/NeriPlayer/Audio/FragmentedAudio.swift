import Foundation

/// 分段的 MP4（B 站和 YouTube 给的都是）要把每一段的开头都读一遍，系统才知道整首有多长，
/// 等于先下完才出声，一两个小时的视频要等很久。
///
/// 这里把它说成一个带完整目录的普通文件：每一帧都补到同样长，目录靠 `sidx` 就能算出来，不用等下载。
/// 解码器读到一帧自己的结尾就停，补上去的零不影响声音。缓存里存的仍是平台给的原样
nonisolated struct FragmentedAudio {
    struct Fragment: Equatable {
        /// 在原文件里从哪里开始、有多长
        var offset: Int64
        var size: Int
        var firstFrame: Int
        var frames: Int

        var end: Int64 { offset + Int64(size) }
    }

    enum Reading {
        case ready(FragmentedAudio)
        /// 开头这么多字节还不够看，至少要到这里
        case needs(Int64)
        /// 不是这种文件，或者写法不认识，照原样交给系统
        case unsupported
    }

    let fragments: [Fragment]
    /// 每一帧补到多长
    let frameBytes: Int
    let frameCount: Int
    /// 目录，后面紧跟着所有的帧
    let index: Data

    var length: Int64 { Int64(index.count) + Int64(frameCount) * Int64(frameBytes) }

    func fragment(holding frame: Int) -> Int {
        var low = 0, high = fragments.count
        while low + 1 < high {
            let middle = (low + high) / 2
            if fragments[middle].firstFrame <= frame { low = middle } else { high = middle }
        }
        return low
    }

    /// 播放器读到 `position` 之前，原文件要下载到哪里
    func fileEnd(for position: Int64) -> Int64 {
        guard position > Int64(index.count) else { return fragments[0].offset }
        return fragments[fragment(holding: min(frameCount - 1, Int((position - Int64(index.count) - 1) / Int64(frameBytes))))].end
    }

    // MARK: 读懂开头

    static func read(_ head: Data, fileLength: Int64) -> Reading {
        let head = Data(head)
        var movie: Range<Int>?, brand: Range<Int>?, map: Range<Int>?
        var offset = 0
        while map == nil {
            guard offset + 8 <= head.count else { return Int64(offset + 8) > fileLength ? .unsupported : .needs(Int64(offset + 8)) }
            let size = head.number(at: offset, bytes: 4), type = head.name(at: offset + 4)
            if offset == 0, type != "ftyp" { return .unsupported }
            guard size >= 8, size <= 8 << 20, type != "moof", type != "mdat" else { return .unsupported }
            let box = offset..<offset + size
            if ["ftyp", "moov", "sidx"].contains(type), box.upperBound > head.count {
                return Int64(box.upperBound) > fileLength ? .unsupported : .needs(Int64(box.upperBound))
            }
            if type == "ftyp" { brand = box }
            if type == "moov" { movie = box }
            if type == "sidx" { map = box }
            offset = box.upperBound
        }
        guard brand != nil, let movie, let map, map.count >= 44, let track = Track(head, movie) else { return .unsupported }
        let first = map.upperBound + head.firstOffset(map)
        guard let start = Mp4Fragment.start(of: head, at: first, size: head.firstSize(map)) else {
            let needed = Int64(max(first, head.count) + 64 << 10)
            return Int64(head.count) >= fileLength ? .unsupported : .needs(min(fileLength, needed))
        }
        // 第一段对得上才敢相信目录，后面的段落都是同一个工具切出来的
        let duration = start.defaultDuration ?? track.frameDuration
        guard duration > 0, start.hasSteadyDuration,
              let fragments = fragments(head, map, from: first, timescale: track.timescale, frameDuration: duration, fileLength: fileLength),
              start.frames.count == fragments[0].frames || fragments.count == 1,
              start.frames.allSatisfy({ $0.count <= track.frameBytes }) else { return .unsupported }
        return .ready(FragmentedAudio(fragments: fragments, track: track, frameDuration: duration))
    }

    private init(fragments: [Fragment], track: Track, frameDuration: Int) {
        self.fragments = fragments
        frameBytes = track.frameBytes
        frameCount = fragments.last.map { $0.firstFrame + $0.frames } ?? 0
        index = track.index(frameCount: frameCount, frameDuration: frameDuration)
    }

    private static func fragments(_ head: Data, _ map: Range<Int>, from first: Int, timescale: Int, frameDuration: Int, fileLength: Int64) -> [Fragment]? {
        let isLong = head[map.lowerBound + 8] != 0
        let scale = head.number(at: map.lowerBound + 16, bytes: 4)
        // 从零开始的才和播放进度对得上
        guard scale > 0, head.number(at: map.lowerBound + 20, bytes: isLong ? 8 : 4) == 0 else { return nil }
        let list = map.lowerBound + (isLong ? 40 : 32)
        let count = head.number(at: list - 2, bytes: 2)
        guard count > 0, list + count * 12 <= map.upperBound else { return nil }
        var result: [Fragment] = []
        result.reserveCapacity(count)
        var offset = Int64(first), frame = 0
        for row in 0..<count {
            let size = head.number(at: list + row * 12, bytes: 4), length = head.number(at: list + row * 12 + 4, bytes: 4)
            // 最高位是 1 说明指向的是另一份目录
            guard size > 8, size < 1 << 31 else { return nil }
            // 坏掉的文件里什么数都可能有，乘出来放不下就当认不出
            let (units, isTooLong) = length.multipliedReportingOverflow(by: timescale), (unit, isTooFine) = scale.multipliedReportingOverflow(by: frameDuration)
            guard !isTooLong, !isTooFine, units > 0, unit > 0 else { return nil }
            // 只有最后一段可以不是整数帧
            guard units % unit == 0 || row == count - 1, units / unit < 1 << 31 else { return nil }
            let frames = units / unit + (units % unit == 0 ? 0 : 1)
            result.append(Fragment(offset: offset, size: size, firstFrame: frame, frames: frames))
            offset += Int64(size)
            frame += frames
        }
        return offset <= fileLength && frame < 1 << 31 ? result : nil
    }

    // MARK: 写目录

    private struct Track {
        let timescale: Int
        let frameDuration: Int
        let frameBytes: Int
        private let samples: Data, handler: Data, source: Data
        private let delay: Int

        init?(_ head: Data, _ movie: Range<Int>) {
            let tracks = head.boxes(in: movie, named: "trak")
            guard tracks.count == 1, let media = head.box("mdia", in: tracks[0]), let clock = head.box("mdhd", in: media),
                  let handler = head.box("hdlr", in: media), handler.count >= 20, head.name(at: handler.lowerBound + 16) == "soun",
                  let information = head.box("minf", in: media), let source = head.box("dinf", in: information),
                  let table = head.box("stbl", in: information), let samples = head.box("stsd", in: table),
                  let extends = head.box("mvex", in: movie).flatMap({ head.box("trex", in: $0) }), extends.count >= 32,
                  let channels = Self.channels(head, samples) else { return nil }
            timescale = head.number(at: clock.lowerBound + (head[clock.lowerBound + 8] == 1 ? 28 : 20), bytes: 4)
            frameDuration = head.number(at: extends.lowerBound + 20, bytes: 4)
            // AAC 规定每个声道一帧最多 6144 位，再长解码器就不收了
            frameBytes = 768 * channels
            (self.samples, self.handler, self.source) = (Data(head[samples]), Data(head[handler]), Data(head[source]))
            guard timescale > 0 else { return nil }
            guard let edits = head.box("edts", in: tracks[0]).flatMap({ head.box("elst", in: $0) }) else {
                delay = 0
                return
            }
            let isLong = head[edits.lowerBound + 8] == 1
            guard head.number(at: edits.lowerBound + 12, bytes: 4) == 1, edits.count >= (isLong ? 36 : 28) else { return nil }
            delay = head.number(at: edits.lowerBound + (isLong ? 24 : 20), bytes: isLong ? 8 : 4)
            // 全是 1 表示开头空着一段
            guard delay < timescale else { return nil }
        }

        /// 只认没加密的 AAC，返回声道数。别的编码补了零不一定放得出来
        private static func channels(_ head: Data, _ samples: Range<Int>) -> Int? {
            let entry = samples.lowerBound + 16
            guard samples.count > 52, head.number(at: samples.lowerBound + 12, bytes: 4) == 1, head.name(at: entry + 4) == "mp4a",
                  let mark = head[entry..<samples.upperBound].firstRange(of: Data("esds".utf8)) else { return nil }
            var at = mark.upperBound + 4
            func descriptor(_ tag: UInt8) -> Bool {
                guard at < samples.upperBound, head[at] == tag else { return false }
                at += 1
                while at < samples.upperBound, head[at] & 0x80 != 0 { at += 1 }
                at += 1
                return at < samples.upperBound
            }
            guard descriptor(3) else { return nil }
            at += 3
            guard descriptor(4), head[at] == 0x40 else { return nil }
            at += 13
            guard descriptor(5), [2, 5, 29].contains(head[at] >> 3), at + 1 < samples.upperBound else { return nil }
            // 看编码里写的声道数。HE-AAC v2 外面写着两个，编码里只有一个
            let rate = (head[at] & 7) << 1 | head[at + 1] >> 7, layout = Int(head[at + 1] >> 3 & 15)
            return rate < 13 && (1...7).contains(layout) ? (layout == 7 ? 8 : layout) : nil
        }

        func index(frameCount: Int, frameDuration: Int) -> Data {
            let brand = Self.box("ftyp", Data("M4A \0\0\0\0M4A mp42isom".utf8)), payload = frameCount * frameBytes
            let isLarge = payload > 0xF000_0000
            let mark = isLarge ? Self.numbers(1) + Data("mdat".utf8) + Self.long(payload + 16) : Self.numbers(payload + 8) + Data("mdat".utf8)
            let size = movie(frameCount, frameDuration, start: 0, isLarge: isLarge).count
            return brand + movie(frameCount, frameDuration, start: brand.count + size + mark.count, isLarge: isLarge) + mark
        }

        private func movie(_ count: Int, _ frameDuration: Int, start: Int, isLarge: Bool) -> Data {
            // 一秒左右一块，拖动时不会多读
            let chunk = max(1, min(count, timescale / frameDuration)), whole = count / chunk, rest = count % chunk
            let length = count * frameDuration
            func clock(_ name: String, _ tail: Data) -> Data { Self.box(name, Data([1, 0, 0, 0]) + Data(count: 16) + Self.numbers(timescale) + Self.long(length) + tail) }
            let matrix = Self.numbers(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x4000_0000)
            let header = clock("mvhd", Self.numbers(0x10000, 0x100_0000) + Data(count: 8) + matrix + Data(count: 24) + Self.numbers(2))
            let track = Self.box("tkhd", Data([1, 0, 0, 7]) + Data(count: 16) + Self.numbers(1, 0) + Self.long(length - delay) + Data(count: 8) + Self.numbers(0, 0x100_0000) + matrix + Data(count: 8))
            let edits = delay == 0 ? Data() : Self.box("edts", Self.box("elst", Data([1, 0, 0, 0]) + Self.numbers(1) + Self.long(length - delay) + Self.long(delay) + Self.numbers(0x10000)))
            let runs = Self.numbers(0, rest > 0 ? 2 : 1, 1, chunk, 1) + (rest > 0 ? Self.numbers(whole + 1, rest, 1) : Data())
            var places = Self.numbers(0, whole + (rest > 0 ? 1 : 0))
            for block in 0..<whole + (rest > 0 ? 1 : 0) {
                let place = start + block * chunk * frameBytes
                places += isLarge ? Self.long(place) : Self.numbers(place)
            }
            let table = Self.box("stbl", samples + Self.box("stts", Self.numbers(0, 1, count, frameDuration)) + Self.box("stsc", runs)
                + Self.box("stsz", Self.numbers(0, frameBytes, count)) + Self.box(isLarge ? "co64" : "stco", places))
            let media = Self.box("mdia", clock("mdhd", Self.numbers(0x55C4_0000)) + handler + Self.box("minf", Self.box("smhd", Data(count: 8)) + source + table))
            return Self.box("moov", header + Self.box("trak", track + edits + media))
        }

        private static func box(_ name: String, _ body: Data) -> Data { numbers(body.count + 8) + Data(name.utf8) + body }
        private static func numbers(_ values: Int...) -> Data { values.reduce(into: Data()) { data, value in withUnsafeBytes(of: UInt32(value).bigEndian) { data.append(contentsOf: $0) } } }
        private static func long(_ value: Int) -> Data { withUnsafeBytes(of: UInt64(value).bigEndian) { Data($0) } }
    }
}

/// 一段里每一帧在哪里。边下边读，下到哪里认到哪里
nonisolated struct Mp4Fragment {
    /// 相对这一段开头的位置
    private(set) var frames: [Range<Int>] = []
    /// 已经看到哪里，都是整个的盒子
    private(set) var scanned = 0
    /// `tfhd` 里写了自己的帧长时才有
    private(set) var defaultDuration: Int?
    /// 每一帧一样长
    private(set) var hasSteadyDuration = true

    /// `offset` 是这一段在原文件里的位置，`read` 读不到那么多时返回空
    mutating func scan(upTo available: Int, offset: Int64, read: (_ at: Int, _ count: Int) -> Data?) {
        while scanned + 8 <= available, let mark = read(scanned, 8) {
            var size = mark.number(at: 0, bytes: 4)
            if size == 1, scanned + 16 <= available, let long = read(scanned + 8, 8) { size = long.number(at: 0, bytes: 8) }
            guard size >= 8 else { return }
            if mark.name(at: 4) == "moof" {
                guard scanned + size <= available, let box = read(scanned, size), add(box, at: scanned, offset: offset) else { return }
            }
            scanned += size
        }
    }

    /// 只看这一段，后面几段的帧不能算进来
    static func start(of head: Data, at offset: Int, size: Int) -> Mp4Fragment? {
        guard offset < head.count else { return nil }
        var fragment = Mp4Fragment()
        fragment.scan(upTo: min(size, head.count - offset), offset: Int64(offset)) { Data(head[offset + $0..<offset + $0 + $1]) }
        return fragment.frames.isEmpty ? nil : fragment
    }

    private mutating func add(_ box: Data, at start: Int, offset: Int64) -> Bool {
        let tracks = box.boxes(in: 0..<box.count, named: "traf")
        guard tracks.count == 1, let header = box.box("tfhd", in: tracks[0]), header.count >= 16 else { return false }
        let flags = box.number(at: header.lowerBound + 8, bytes: 4) & 0xFFFFFF
        var at = header.lowerBound + 16, base = start, defaultSize = 0
        func next(_ bit: Int, _ bytes: Int) -> Int? {
            guard flags & bit != 0, at + bytes <= header.upperBound else { return nil }
            defer { at += bytes }
            return box.number(at: at, bytes: bytes)
        }
        if let place = next(1, 8) { base = place - Int(offset) }
        _ = next(2, 4)
        if let duration = next(8, 4) { defaultDuration = duration }
        if let size = next(16, 4) { defaultSize = size }
        var position = base
        for run in box.boxes(in: tracks[0], named: "trun") {
            guard run.count >= 16 else { return false }
            let flags = box.number(at: run.lowerBound + 8, bytes: 4) & 0xFFFFFF, count = box.number(at: run.lowerBound + 12, bytes: 4)
            var at = run.lowerBound + 16
            if flags & 1 != 0, at + 4 <= run.upperBound {
                position = base + Int(Int32(truncatingIfNeeded: box.number(at: at, bytes: 4)))
                at += 4
            }
            if flags & 4 != 0 { at += 4 }
            if flags & 0x100 != 0 { hasSteadyDuration = false }
            let step = [0x100, 0x200, 0x400, 0x800].reduce(0) { flags & $1 != 0 ? $0 + 4 : $0 }, sizeAt = flags & 0x100 != 0 ? 4 : 0
            guard position >= 0, count < 1 << 20, at + step * count <= run.upperBound else { return false }
            for row in 0..<count {
                let size = flags & 0x200 != 0 ? box.number(at: at + row * step + sizeAt, bytes: 4) : defaultSize
                guard size > 0 else { return false }
                frames.append(position..<position + size)
                position += size
            }
        }
        return true
    }
}

nonisolated private extension Data {
    /// 大端的整数。调用的地方保证没有越界
    func number(at offset: Int, bytes: Int) -> Int {
        let value = self[startIndex + offset..<startIndex + offset + bytes].reduce(0) { $0 << 8 | Int($1) }
        // 八个字节的数大得不像话，或者当成负数了，都收到一个加减不会溢出的大数，后面自然对不上
        return 0...Self.farAway ~= value ? value : Self.farAway
    }

    private static var farAway: Int { 1 << 56 }

    func name(at offset: Int) -> String { String(decoding: self[startIndex + offset..<startIndex + offset + 4], as: UTF8.self) }

    /// `sidx` 之后隔多远才是第一段
    func firstOffset(_ map: Range<Int>) -> Int {
        self[map.lowerBound + 8] == 0 ? number(at: map.lowerBound + 24, bytes: 4) : number(at: map.lowerBound + 28, bytes: 8)
    }

    /// 目录里第一段有多长，目录是空的就是零
    func firstSize(_ map: Range<Int>) -> Int {
        let row = map.lowerBound + (self[map.lowerBound + 8] == 0 ? 32 : 40)
        return row + 4 <= map.upperBound ? number(at: row, bytes: 4) : 0
    }

    /// 某个盒子里面的一层，返回的范围连同开头的长度和名字
    func boxes(in parent: Range<Int>, named name: String) -> [Range<Int>] {
        var found: [Range<Int>] = [], offset = parent.lowerBound + 8
        while offset + 8 <= parent.upperBound {
            let size = number(at: offset, bytes: 4)
            guard size >= 8, offset + size <= parent.upperBound else { break }
            if self.name(at: offset + 4) == name { found.append(offset..<offset + size) }
            offset += size
        }
        return found
    }

    func box(_ name: String, in parent: Range<Int>) -> Range<Int>? { boxes(in: parent, named: name).first }
}
