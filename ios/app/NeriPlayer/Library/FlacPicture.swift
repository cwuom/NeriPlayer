import Foundation

/// 系统能读 FLAC 的文字标签，却不给内嵌封面，这里只解析 PICTURE 这一种块
nonisolated enum FlacPicture {
    private static let maxPictureBytes = 24 << 20

    static func read(from url: URL) -> Data? {
        guard let file = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? file.close() }
        guard let magic = try? file.read(upToCount: 4), magic == Data("fLaC".utf8) else { return nil }
        var fallback: Data?
        while let header = try? file.read(upToCount: 4), header.count == 4 {
            let isLast = header[header.startIndex] & 0x80 != 0
            let type = header[header.startIndex] & 0x7f
            let length = header.dropFirst().reduce(0) { $0 << 8 | Int($1) }
            if type == 6, length <= maxPictureBytes, let block = try? file.read(upToCount: length), block.count == length {
                if let (kind, data) = parse(block) {
                    // 3 是正面封面，优先用它
                    if kind == 3 { return data }
                    fallback = fallback ?? data
                }
            } else {
                guard let here = try? file.offset(), (try? file.seek(toOffset: here + UInt64(length))) != nil else { break }
            }
            if isLast { break }
        }
        return fallback
    }

    static func parse(_ block: Data) -> (kind: UInt32, data: Data)? {
        var offset = block.startIndex
        func number() -> UInt32? {
            guard block.endIndex - offset >= 4 else { return nil }
            defer { offset += 4 }
            return block[offset..<offset + 4].reduce(0) { $0 << 8 | UInt32($1) }
        }
        func skip(_ count: UInt32) -> Bool {
            guard block.endIndex - offset >= Int(count) else { return false }
            offset += Int(count)
            return true
        }
        guard let kind = number(), let mime = number(), skip(mime), let description = number(), skip(description),
              skip(16), let size = number(), size > 0, block.endIndex - offset >= Int(size)
        else { return nil }
        return (kind, Data(block[offset..<offset + Int(size)]))
    }
}
