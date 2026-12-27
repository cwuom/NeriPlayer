import AVFoundation
import NeriCore

/// 房主手里正在分享的一份声音。自己放的和别人来取的是同一份，正在下载的也可以边下边给
nonisolated final class RoomAudioFile: LanAudioFile, @unchecked Sendable {
    private enum Content {
        case file(URL)
        case cached(StreamCache.Hold)
        case loading(StreamLoader)
    }

    let path: String
    let mimeType: String
    let lengthBytes: Int64
    private let content: Content

    private init(_ content: Content, path: String, type: AudioContainer?, length: Int64) {
        (self.content, self.path, lengthBytes) = (content, path, length)
        mimeType = type?.rawValue ?? "application/octet-stream"
    }

    /// 在线的要等拿到文件头，知道多长、什么格式才算打开
    static func open(_ stream: ResolvedStream, cache: StreamCache, network: StreamNetwork) async throws -> RoomAudioFile {
        guard !stream.isLocalFile, let address = URL(string: stream.url) else { return try complete(URL(filePath: stream.url)) { .file($0) } }
        if let hold = cache.hold(key: stream.cacheKey) { return try complete(hold.url) { _ in .cached(hold) } }
        let loader = StreamLoader(source: StreamSource(stream, url: address), cache: cache, network: network)
        let head = try await loader.open()
        return RoomAudioFile(.loading(loader), path: head.file.path, type: AudioContainer(head: head.start), length: head.length)
    }

    private static func complete(_ url: URL, _ content: (URL) -> Content) throws -> RoomAudioFile {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let head = try handle.read(upToCount: 64) ?? Data()
        let length = try handle.seekToEnd()
        guard length > 0 else { throw CocoaError(.fileReadCorruptFile) }
        return RoomAudioFile(content(url), path: url.path, type: AudioContainer(head: head) ?? AudioContainer(fileExtension: url.pathExtension), length: Int64(length))
    }

    func available(offset: Int64) -> Int64 {
        guard case .loading(let loader) = content else { return lengthBytes - offset }
        return loader.available(from: offset, of: lengthBytes)
    }

    /// 留着的引用放掉就收尾，正在放的那份会等播放器也放手
    func close() {}

    /// 没下完的文件不能先通读一遍，拖动位置就按文件自己的索引算
    func makeAsset() -> AVURLAsset {
        switch content {
        case .file(let url): AVURLAsset(url: url, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])
        case .cached(let hold): AVURLAsset(url: hold.url, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])
        case .loading(let loader): loader.makeAsset()
        }
    }

    /// 系统会不会照文件写的长度去裁开头那段空白，看不出来时为空
    var honorsDelay: Bool? {
        switch content {
        case .file(let url): Self.honorsDelay(url)
        case .cached(let hold): Self.honorsDelay(hold.url)
        case .loading(let loader): loader.honorsDelay
        }
    }

    private static func honorsDelay(_ url: URL) -> Bool? {
        guard let handle = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? handle.close() }
        return Mp4Header.honorsDelay { offset, count in
            guard (try? handle.seek(toOffset: UInt64(offset))) != nil else { return nil }
            return try? handle.read(upToCount: count)
        }
    }

    var failedOnNetwork: Bool { if case .loading(let loader) = content { loader.failedOnNetwork } else { false } }
}
