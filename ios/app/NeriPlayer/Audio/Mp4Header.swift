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
