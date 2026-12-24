import Foundation
import Testing
@testable import NeriPlayer

struct ByteRangesTests {
    /// 随机写入，和最笨的逐字节记录对比
    @Test(arguments: 0..<20)
    func matchesByteByByteBookkeeping(seed: UInt64) {
        var random = SeededRandom(state: seed + 1)
        var ranges = ByteRanges()
        var bytes = Set<Int64>()
        for _ in 0..<60 {
            let start = Int64.random(in: 0..<300, using: &random), length = Int64.random(in: 0..<25, using: &random)
            ranges.insert(start..<(start + length))
            bytes.formUnion(start..<(start + length))
        }
        #expect(ranges.totalBytes == Int64(bytes.count))
        for (a, b) in zip(ranges.spans, ranges.spans.dropFirst()) { #expect(a.end < b.start) }
        for offset in Int64(0)..<330 {
            var end = offset
            while bytes.contains(end) { end += 1 }
            #expect(ranges.contiguousEnd(from: offset) == end)
            #expect(ranges.nextStart(after: offset) == ranges.spans.map(\.start).first { $0 > offset })
        }
    }

    @Test func coversOnlyUnbrokenData() {
        var ranges = ByteRanges()
        ranges.insert(0..<10)
        ranges.insert(20..<30)
        #expect(!ranges.covers(0..<30))
        ranges.insert(10..<20)
        #expect(ranges.covers(0..<30))
        #expect(ranges.spans.count == 1)
    }
}

struct Mp4HeaderTests {
    private func box(_ type: String, _ body: Data) -> Data { Data(bigEndian(UInt32(body.count + 8))) + Data(type.utf8) + body }

    private func header(fragmented: Bool, version: UInt8 = 0) -> Data {
        let duration = version == 1 ? Data(repeating: 0xAB, count: 8) : Data(repeating: 0xAB, count: 4)
        let mdhd = Data([version, 0, 0, 0]) + Data(count: version == 1 ? 20 : 12) + duration + Data(count: 4)
        let track = box("trak", box("tkhd", Data(count: 84)) + box("mdia", box("mdhd", mdhd)))
        return box("ftyp", Data(count: 16)) + box("moov", track + (fragmented ? box("mvex", Data(count: 32)) : Data()))
    }

    @Test(arguments: [UInt8(0), 1])
    func findsExactlyTheDurationField(version: UInt8) {
        let data = header(fragmented: true, version: version)
        let fields = Mp4Header.surplusDurations(in: data)
        #expect(fields.count == 1)
        #expect(fields.first.map { data[$0] } == Data(repeating: 0xAB, count: version == 1 ? 8 : 4))
    }

    @Test func leavesOrdinaryAndBrokenFilesAlone() {
        #expect(Mp4Header.surplusDurations(in: header(fragmented: false)).isEmpty)
        let whole = header(fragmented: true)
        for length in 0..<whole.count { #expect(Mp4Header.surplusDurations(in: whole.prefix(length)).isEmpty) }
        #expect(Mp4Header.surplusDurations(in: Data(repeating: 0xFF, count: 4096)).isEmpty)
    }

    @Test func repairsADownloadedFileInPlace() throws {
        let url = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url) }
        let original = header(fragmented: true) + Data(repeating: 9, count: 100_000)
        try original.write(to: url)
        Mp4Header.repair(url)
        let field = try #require(Mp4Header.surplusDurations(in: original).first)
        var expected = original
        expected.replaceSubrange(field, with: Data(count: field.count))
        #expect(try Data(contentsOf: url) == expected)
    }

    /// 切片的起始下标不是零，读取时要按自己的起点算
    @Test func worksOnSlices() {
        let whole = Data(count: 7) + header(fragmented: true)
        #expect(Mp4Header.surplusDurations(in: whole.dropFirst(7)) == Mp4Header.surplusDurations(in: header(fragmented: true)))
    }
}

struct FlacPictureTests {
    private func picture(kind: UInt32, _ image: Data) -> Data {
        bigEndian(kind) + bigEndian(UInt32(10)) + Data("image/jpeg".utf8) + bigEndian(UInt32(3)) + Data("abc".utf8) + Data(count: 16)
            + bigEndian(UInt32(image.count)) + image
    }

    private func write(_ blocks: [(type: UInt8, body: Data)]) throws -> URL {
        var data = Data("fLaC".utf8)
        for (index, block) in blocks.enumerated() {
            data.append(block.type | (index == blocks.count - 1 ? 0x80 : 0))
            data.append(contentsOf: bigEndian(UInt32(block.body.count)).suffix(3))
            data.append(block.body)
        }
        let url = FileManager.default.temporaryDirectory.appending(path: "\(UUID().uuidString).flac")
        try data.write(to: url)
        return url
    }

    @Test func prefersTheFrontCover() throws {
        let back = Data(repeating: 1, count: 50), front = Data(repeating: 2, count: 90)
        let url = try write([(0, Data(count: 34)), (6, picture(kind: 4, back)), (4, Data(count: 20)), (6, picture(kind: 3, front))])
        defer { try? FileManager.default.removeItem(at: url) }
        #expect(FlacPicture.read(from: url) == front)
    }

    @Test func fallsBackToAnyPictureAndSurvivesDamage() throws {
        let image = Data(repeating: 7, count: 40), block = picture(kind: 0, image)
        let url = try write([(6, block)])
        defer { try? FileManager.default.removeItem(at: url) }
        #expect(FlacPicture.read(from: url) == image)
        for length in 0..<block.count { #expect(FlacPicture.parse(block.prefix(length)) == nil) }
        let broken = try write([(6, block.prefix(30))])
        defer { try? FileManager.default.removeItem(at: broken) }
        #expect(FlacPicture.read(from: broken) == nil)
    }
}

struct StreamCacheTests {
    private let scratch = Scratch()
    private var folder: URL { scratch.folder }

    private func source(_ key: String, ext: String = "mp3") -> StreamSource {
        StreamSource(key: key, url: URL(string: "https://example.com/a")!, fileExtension: ext)
    }

    private func fill(_ cache: StreamCache, _ key: String, bytes: Int, complete: Bool = true) throws {
        try cache.queue.sync {
            let entry = cache.acquire(source(key))
            entry.describe(length: Int64(complete ? bytes : bytes * 2), mimeType: "audio/mpeg")
            try entry.write(Data(repeating: 5, count: bytes), at: 0)
            try entry.prepareHead(length: min(bytes, 1024))
            cache.release(entry)
        }
    }

    @Test func remembersFinishedSongsAcrossLaunches() throws {
        defer { try? FileManager.default.removeItem(at: folder) }
        try fill(StreamCache(directory: folder, limitBytes: 1 << 30), "a", bytes: 5000)
        try fill(StreamCache(directory: folder, limitBytes: 1 << 30), "half", bytes: 5000, complete: false)
        let reopened = StreamCache(directory: folder, limitBytes: 1 << 30)
        let file = try #require(reopened.completeFile(key: "a"))
        #expect(try Data(contentsOf: file).count == 5000)
        #expect(reopened.completeFile(key: "half") == nil)
        #expect(reopened.completeFile(key: "missing") == nil)
    }

    /// 平台没有说长度时要等收完才知道。前面满 1 MB 已经自动存过一次，后来补上的长度也要存下来
    @Test func aLengthLearnedAtTheEndIsRemembered() throws {
        defer { try? FileManager.default.removeItem(at: folder) }
        let cache = StreamCache(directory: folder, limitBytes: 1 << 30)
        let size = 1 << 20
        try cache.queue.sync {
            let entry = cache.acquire(source("a"))
            try entry.write(Data(repeating: 1, count: size), at: 0)
            entry.describe(length: Int64(size), mimeType: "audio/mpeg")
            try entry.prepareHead(length: 0)
            cache.release(entry)
        }
        #expect(StreamCache(directory: folder, limitBytes: 1 << 30).completeFile(key: "a") != nil)
    }

    @Test func dropsTheLeastRecentlyPlayedButNeverTheOneInUse() async throws {
        defer { try? FileManager.default.removeItem(at: folder) }
        let cache = StreamCache(directory: folder, limitBytes: 1 << 30)
        for key in ["old", "middle", "new"] {
            try fill(cache, key, bytes: 200_000)
            try await Task.sleep(for: .milliseconds(20))
        }
        // “old”最久没听，但正在播放
        let playing = cache.queue.sync { cache.acquire(source("old")) }
        cache.setLimit(450_000)
        _ = await cache.usedBytes()
        #expect(cache.completeFile(key: "old") != nil)
        #expect(cache.completeFile(key: "middle") == nil)
        #expect(cache.completeFile(key: "new") != nil)
        cache.queue.sync { cache.release(playing) }
    }

    /// 播放器直接打开的完整文件，清理和腾地方时都不能删
    @Test func finishedSongsBeingPlayedAreKept() async throws {
        defer { try? FileManager.default.removeItem(at: folder) }
        let cache = StreamCache(directory: folder, limitBytes: 1 << 30)
        for key in ["playing", "other"] { try fill(cache, key, bytes: 5000) }
        var hold = cache.hold(key: "playing"), again = cache.hold(key: "playing")
        #expect(hold?.key == "playing")
        #expect(cache.hold(key: "missing") == nil)
        await cache.clear()
        #expect(cache.completeFile(key: "other") == nil)
        #expect(cache.completeFile(key: "playing") != nil)
        cache.queue.sync { cache.makeRoom() }
        #expect(cache.completeFile(key: "playing") != nil)
        hold = nil
        await cache.clear()
        #expect(cache.completeFile(key: "playing") != nil, "还有一处在用")
        again = nil
        await cache.clear()
        #expect(cache.completeFile(key: "playing") == nil)
        _ = (hold, again)
    }

    @Test func startsOverWhenThePlatformReplacesTheFile() throws {
        defer { try? FileManager.default.removeItem(at: folder) }
        let cache = StreamCache(directory: folder, limitBytes: 1 << 30)
        try fill(cache, "a", bytes: 4000)
        cache.queue.sync {
            let entry = cache.acquire(source("a"))
            entry.describe(length: 9000, mimeType: nil)
            #expect(entry.info.ranges.totalBytes == 0)
            #expect(entry.info.contentLength == 9000)
            cache.release(entry)
        }
        #expect(cache.completeFile(key: "a") == nil)
    }

    @Test func strangeExtensionsCannotEscapeTheFolder() {
        defer { try? FileManager.default.removeItem(at: folder) }
        let cache = StreamCache(directory: folder, limitBytes: 1 << 30)
        cache.queue.sync {
            let entry = cache.acquire(source("a", ext: "../../m4a"))
            #expect(entry.fileURL.deletingLastPathComponent().standardizedFileURL == folder.standardizedFileURL)
            #expect(entry.fileURL.pathExtension == "m4a")
            cache.release(entry)
        }
    }
}

private func bigEndian(_ value: UInt32) -> Data { withUnsafeBytes(of: value.bigEndian) { Data($0) } }

private struct SeededRandom: RandomNumberGenerator {
    var state: UInt64

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}
