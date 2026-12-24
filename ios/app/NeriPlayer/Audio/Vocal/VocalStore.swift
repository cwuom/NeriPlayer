import CryptoKit
import Foundation

/// 一首歌算好的人声，存成一个稀疏文件：算到哪里写到哪里，重播时直接用。
/// 音频线程通过内存映射读，写用普通的写文件，磁盘满了只会报错
nonisolated final class VocalStore: @unchecked Sendable {
    struct Layout: Equatable {
        /// 人声的采样率，44100 或 48000
        var rate: Int
        /// 原曲是人声的多少倍
        var ratio: Int
        var window: Int
        var hop: Int
        var count: Int

        /// 相邻两个窗口重叠 12%，和安卓的均衡档一样
        init?(rate: Int, seconds: Double) {
            let ratio = [44_100, 48_000].contains(rate) ? 1 : [88_200, 96_000].contains(rate) ? 2 : [176_400, 192_000].contains(rate) ? 4 : 0
            guard ratio > 0, seconds > 0, let window = VocalSeparator.window(rate: rate / ratio) else { return nil }
            self.rate = rate / ratio
            self.ratio = ratio
            self.window = window
            let fade = window * 12 / 100
            hop = window - fade
            count = max(1, Int(((seconds * Double(self.rate) - Double(fade)) / Double(hop)).rounded(.up)))
        }

        func index(ms: Int64) -> Int { min(count - 1, max(0, Int(ms) * rate / 1000 / hop)) }
        func startMs(_ index: Int) -> Int64 { Int64(index * hop) * 1000 / Int64(rate) }
    }

    private static let head = 16 << 10, flags = 64, magic: UInt32 = 0x314F_564E
    static let limit = head - flags

    let layout: Layout
    let url: URL
    private let file: Int32
    private let map: UnsafeMutableRawPointer
    private let size: Int
    private let done: UnsafeMutablePointer<UInt8>

    var track: NeriVocalTrack {
        NeriVocalTrack(
            samples: UnsafePointer((map + Self.head).assumingMemoryBound(to: Int16.self)), done: UnsafePointer(done),
            count: Int32(layout.count), window: Int32(layout.window), hop: Int32(layout.hop), ratio: Int32(layout.ratio)
        )
    }

    /// 文件已经在就接着用。`keeps` 为假时文件打开后立刻从文件夹里拿掉，用完自动消失
    init(url: URL, layout: Layout, keeps: Bool) throws {
        guard layout.count <= Self.limit else { throw CocoaError(.fileWriteOutOfSpace) }
        self.layout = layout
        self.url = url
        size = Self.head + layout.count * layout.window * 4
        let numbers = [Self.magic, UInt32(layout.rate), UInt32(layout.ratio), UInt32(layout.window), UInt32(layout.hop), UInt32(layout.count)]
        let header = numbers.withUnsafeBytes { Data($0) }
        var file = open(url.path, O_RDWR | O_CREAT, 0o644)
        guard file >= 0 else { throw POSIXError(.init(rawValue: errno) ?? .EIO) }
        done = .allocate(capacity: Self.limit)
        done.initialize(repeating: 0, count: Self.limit)
        var first = [UInt8](repeating: 0, count: Self.head)
        let known = pread(file, &first, Self.head, 0) == Self.head && lseek(file, 0, SEEK_END) == size && Data(first.prefix(header.count)) == header
        var failure: Int32 = 0
        if known {
            for index in 0..<layout.count { done[index] = first[Self.flags + index] == 1 ? 1 : 0 }
        } else {
            first = [UInt8](header) + [UInt8](repeating: 0, count: Self.head - header.count)
            // 长度或采样率变了要另起一份。旧的可能还被正在淡出的那首映射着，就地清空会让音频线程读到不存在的地方
            close(file)
            unlink(url.path)
            file = open(url.path, O_RDWR | O_CREAT | O_TRUNC, 0o644)
            if file < 0 || pwrite(file, first, Self.head, 0) != Self.head || ftruncate(file, off_t(size)) != 0 { failure = errno }
        }
        let mapped = failure == 0 ? mmap(nil, size, PROT_READ, MAP_SHARED, file, 0) : MAP_FAILED
        guard let mapped, mapped != MAP_FAILED else {
            if file >= 0 { close(file) }
            done.deallocate()
            unlink(url.path)
            throw POSIXError(.init(rawValue: failure == 0 ? errno : failure) ?? .EIO)
        }
        map = mapped
        self.file = file
        if keeps { try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path) } else { unlink(url.path) }
    }

    deinit {
        munmap(map, size)
        close(file)
        done.deallocate()
    }

    func isDone(_ index: Int) -> Bool { index >= 0 && index < layout.count && done[index] != 0 }

    func write(_ index: Int, _ samples: [Int16]) throws {
        let bytes = layout.window * 4, start = Self.head + index * bytes
        var written = 0
        try samples.withUnsafeBytes { source in
            while written < bytes {
                let count = pwrite(file, source.baseAddress! + written, bytes - written, off_t(start + written))
                guard count > 0 else { throw POSIXError(.init(rawValue: errno) ?? .EIO) }
                written += count
            }
        }
        neri_vocal_track_mark(done, Int32(index))
        var flag: UInt8 = 1
        pwrite(file, &flag, 1, off_t(Self.flags + index))
    }

    /// 几个小时长的录音不能全留着，放过的腾出空间
    func drop(_ index: Int) {
        guard isDone(index) else { return }
        done[index] = 0
        var flag: UInt8 = 0
        pwrite(file, &flag, 1, off_t(Self.flags + index))
        let page = 16 << 10, bytes = layout.window * 4
        let from = (Self.head + index * bytes + page - 1) / page * page, to = (Self.head + (index + 1) * bytes) / page * page
        var hole = fpunchhole_t(fp_flags: 0, reserved: 0, fp_offset: off_t(from), fp_length: off_t(to - from))
        _ = fcntl(file, F_PUNCHHOLE, &hole)
    }

    // MARK: 文件夹

    static func file(for key: String, in folder: URL) -> URL {
        folder.appending(path: SHA256.hash(data: Data(key.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined() + ".vocal")
    }

    /// 最多占多少：剩余空间的三十二分之一，256 MB 到 1 GB 之间，和安卓一样
    static func budget(for folder: URL) -> Int64 {
        let free = (try? folder.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage ?? 0
        return min(1 << 30, max(256 << 20, free / 32))
    }

    static func usedBytes(in folder: URL) -> Int64 { files(in: folder).reduce(0) { $0 + $1.size } }

    /// 先删最久没听的，正在用的不动
    static func trim(_ folder: URL, to limit: Int64, keeping busy: Set<String>) {
        let stored = files(in: folder)
        var total = stored.reduce(0) { $0 + $1.size }
        for file in stored.sorted(by: { $0.usedAt < $1.usedAt }) where total > limit && !busy.contains(file.url.lastPathComponent) {
            try? FileManager.default.removeItem(at: file.url)
            total -= file.size
        }
    }

    private static func files(in folder: URL) -> [(url: URL, size: Int64, usedAt: Date)] {
        let keys: Set<URLResourceKey> = [.totalFileAllocatedSizeKey, .contentModificationDateKey]
        return ((try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: Array(keys))) ?? []).map { url in
            let values = try? url.resourceValues(forKeys: keys)
            return (url, Int64(values?.totalFileAllocatedSize ?? 0), values?.contentModificationDate ?? .distantPast)
        }
    }
}
