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

    /// 有没有写明开头那段空白有多长，看不出来时为空。`read` 读不到时返回空
    static func statesDelay(read: (_ offset: Int64, _ count: Int) -> Data?) -> Bool? {
        var offset: Int64 = 0
        // 每个盒子开头是长度和名字，`moov` 可能在文件最后，挨个跳过去。正常的文件没几个，坏文件里可能多得数不完
        for _ in 0..<64 {
            guard let mark = read(offset, 16), mark.count == 16 else { return nil }
            // 裸的 AAC 没有目录，也就没地方写
            if offset == 0, let type = AudioContainer(head: mark), type == .aac || type == .mp3 { return false }
            var size = number(mark, at: 0, bytes: 4), start = 8
            if size == 1 { (size, start) = (number(mark, at: 8, bytes: 8), 16) }
            // 坏文件里的长度可能大得离谱，加起来会越界
            guard size >= start, size < 1 << 40 else { return nil }
            if String(decoding: mark[mark.startIndex + 4..<mark.startIndex + 8], as: UTF8.self) == "moov" {
                guard size <= 32 << 20, let movie = read(offset + Int64(start), size - start), movie.count == size - start else { return nil }
                return statesDelay(in: movie)
            }
            offset += Int64(size)
        }
        return nil
    }

    /// `movie` 是 `moov` 里面的内容。分段的文件写了系统也不看，照样按惯例去裁，不算写明
    private static func statesDelay(in movie: Data) -> Bool {
        let whole = 0..<movie.count
        guard child("mvex", in: movie, from: whole) == nil else { return false }
        if movie.range(of: Data("iTunSMPB".utf8)) != nil { return true }
        var isStated = false
        forEachBox(in: movie, whole) { type, body in
            guard type == "trak", isSound(movie, body), let edts = child("edts", in: movie, from: body),
                  let list = child("elst", in: movie, from: edts), list.count >= 8 else { return }
            // 版本与标志 4 字节、条数 4 字节，然后每条是时长、从哪里开始、速度
            let width = movie[movie.startIndex + list.lowerBound] == 1 ? 8 : 4, row = width * 2 + 4
            for start in stride(from: list.lowerBound + 8, through: list.upperBound - row, by: row) {
                let from = number(movie, at: start + width, bytes: width)
                // 全是 1 表示开头空着一段
                if from > 0, width == 8 || from != 0xFFFF_FFFF { isStated = true }
            }
        }
        return isStated
    }

    /// 带画面的文件里，画面那一轨也有自己的开头
    private static func isSound(_ movie: Data, _ track: Range<Int>) -> Bool {
        guard let mdia = child("mdia", in: movie, from: track), let hdlr = child("hdlr", in: movie, from: mdia), hdlr.count >= 12 else { return false }
        let start = movie.startIndex + hdlr.lowerBound + 8
        return movie[start..<start + 4] == Data("soun".utf8)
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
