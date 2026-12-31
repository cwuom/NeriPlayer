import Foundation

/// YouTube 的分片 MP4 在 `mdhd` 里又写了一遍总时长，AVFoundation 会把它和各分片的时长相加，
/// 结果进度条是实际的两倍，放到真正的结尾也不会停。分片文件里这个字段本来就该是 0
nonisolated enum Mp4Header {
    /// 直接下载的文件没有经过缓存，在这里补一次同样的修正
    static func repair(_ url: URL) {
        guard let file = try? FileHandle(forUpdating: url) else { return }
        defer { try? file.close() }
        guard let head = try? file.read(upToCount: 64 << 10) else { return }
        for field in surplusDurations(in: head) {
            guard (try? file.seek(toOffset: UInt64(field.lowerBound))) != nil else { return }
            try? file.write(contentsOf: Data(count: field.count))
        }
    }

    /// 需要清零的字节区间；不是分片 MP4 或文件头还不完整时为空
    static func surplusDurations(in head: Data) -> [Range<Int>] {
        guard let moov = child("moov", in: head, from: 0..<head.count), child("mvex", in: head, from: moov) != nil else { return [] }
        var found: [Range<Int>] = []
        forEachBox(in: head, moov) { type, body in
            guard type == "trak", let mdia = child("mdia", in: head, from: body), let mdhd = child("mdhd", in: head, from: mdia),
                  !mdhd.isEmpty else { return }
            // 版本 1 用 64 位时间：版本与标志 4 字节、两个时间戳、时间刻度，然后才是时长
            let isLong = head[head.startIndex + mdhd.lowerBound] == 1
            let start = mdhd.lowerBound + (isLong ? 24 : 16)
            let field = start..<(start + (isLong ? 8 : 4))
            if field.upperBound <= mdhd.upperBound { found.append(field) }
        }
        return found
    }

    /// 系统会不会照文件写的长度去裁开头那段空白，看不出来时为空。`read` 读不到时返回空。
    ///
    /// 写在 `elst` 里的，要同时带着 `sbgp` 才认；没有 `elst` 时认 `iTunSMPB`，分段的文件除外。
    /// 不认的时候按惯例裁 2112 个采样，`elst` 写的那段还会另外再裁一次
    static func honorsDelay(read: (_ offset: Int64, _ count: Int) -> Data?) -> Bool? {
        var offset: Int64 = 0, sound: Data?
        // 每个盒子开头是长度和名字，`moov` 可能在文件最后，挨个跳过去。正常的文件没几个，坏文件里可能多得数不完
        for _ in 0..<64 {
            guard let mark = read(offset, 16), mark.count == 16 else { return nil }
            // 裸的 AAC 没有目录，也就没地方写
            if offset == 0, let type = AudioContainer(head: mark), type == .aac || type == .mp3 { return false }
            var size = number(mark, at: 0, bytes: 4), start = 8
            if size == 1 { (size, start) = (number(mark, at: 8, bytes: 8), 16) }
            // 坏文件里的长度可能大得离谱，加起来会越界
            guard size >= start, size < 1 << 40 else { return nil }
            let name = String(decoding: mark[mark.startIndex + 4..<mark.startIndex + 8], as: UTF8.self)
            if name == "moov" || name == "moof" {
                guard size <= 32 << 20, let body = read(offset + Int64(start), size - start), body.count == size - start else { return nil }
                if name == "moof" {
                    // 分段的文件把 `sbgp` 写在每一段里，看有声音的第一段就够。画面那一轨的不算，它也可能自己占一段
                    guard let sound else { return nil }
                    if let piece = self.piece(of: sound, in: body) { return child("sbgp", in: body, from: piece) != nil }
                    offset += Int64(size)
                    continue
                }
                guard let track = soundTrack(in: body) else { return nil }
                let isFragmented = child("mvex", in: body, from: 0..<body.count) != nil
                guard box("edts/elst", in: body, from: track) != nil else { return !isFragmented && body.range(of: Data("iTunSMPB".utf8)) != nil }
                if box("mdia/minf/stbl/sbgp", in: body, from: track) != nil { return true }
                guard isFragmented, let number = trackNumber(in: body, track) else { return false }
                sound = number
            }
            offset += Int64(size)
        }
        return nil
    }

    /// 带画面的文件里，画面那一轨也有自己的开头，不能看错
    private static func soundTrack(in movie: Data) -> Range<Int>? {
        var found: Range<Int>?
        forEachBox(in: movie, 0..<movie.count) { type, body in
            guard found == nil, type == "trak", let hdlr = box("mdia/hdlr", in: movie, from: body), hdlr.count >= 12 else { return }
            let start = movie.startIndex + hdlr.lowerBound + 8
            if movie[start..<start + 4] == Data("soun".utf8) { found = body }
        }
        return found
    }

    /// 这一轨的编号，每一段里靠它认
    private static func trackNumber(in movie: Data, _ track: Range<Int>) -> Data? {
        guard let header = box("tkhd", in: movie, from: track), !header.isEmpty else { return nil }
        // 版本 1 用 64 位时间：版本与标志 4 字节，两个时间戳，然后才是编号
        let start = header.lowerBound + (movie[movie.startIndex + header.lowerBound] == 1 ? 20 : 12)
        return start + 4 <= header.upperBound ? movie[movie.startIndex + start..<movie.startIndex + start + 4] : nil
    }

    private static func piece(of track: Data, in fragment: Data) -> Range<Int>? {
        var found: Range<Int>?
        forEachBox(in: fragment, 0..<fragment.count) { type, body in
            guard found == nil, type == "traf", let header = box("tfhd", in: fragment, from: body), header.count >= 8 else { return }
            let start = fragment.startIndex + header.lowerBound + 4
            if fragment[start..<start + 4] == track { found = body }
        }
        return found
    }

    /// 一层层往里找
    private static func box(_ path: String, in data: Data, from range: Range<Int>) -> Range<Int>? {
        path.split(separator: "/").reduce(range) { inside, name in inside.flatMap { child(String(name), in: data, from: $0) } }
    }

    private static func number(_ data: Data, at offset: Int, bytes: Int) -> Int {
        data[data.startIndex + offset..<data.startIndex + offset + bytes].reduce(0) { $0 << 8 | Int($1) }
    }

    private static func child(_ name: String, in data: Data, from range: Range<Int>) -> Range<Int>? {
        var result: Range<Int>?
        forEachBox(in: data, range) { type, body in if type == name, result == nil { result = body } }
        return result
    }

    private static func forEachBox(in data: Data, _ range: Range<Int>, _ visit: (String, Range<Int>) -> Void) {
        var offset = range.lowerBound
        while offset + 8 <= range.upperBound {
            let base = data.startIndex + offset
            let size = data[base..<base + 4].reduce(0) { $0 << 8 | Int($1) }
            // 文件头里不会出现 64 位长度的盒子，遇到就说明已经不是要找的结构
            guard size >= 8, offset + size <= range.upperBound else { return }
            visit(String(decoding: data[base + 4..<base + 8], as: UTF8.self), (offset + 8)..<(offset + size))
            offset += size
        }
    }
}
