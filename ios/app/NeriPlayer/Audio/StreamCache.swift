import CryptoKit
import Foundation
import NeriCore

/// 一条在线音频的播放信息，和 Kotlin 类型解耦，方便单独测试
nonisolated struct StreamSource: Sendable {
    var key: String
    var url: URL
    var headers: [String: String] = [:]
    var mimeType: String?
    var fileExtension: String = "mp3"
    /// 从房主的手机那里取。它同时只给一个人传两路，忙的时候等一下再来，不算失败
    var isFromRoom = false
}

/// 出错页面和登录页也会用 200 返回，不能当成声音存下来
nonisolated func isMedia(mimeType: String?) -> Bool {
    guard let type = mimeType?.lowercased() else { return true }
    return !type.hasPrefix("text/") && !type.hasSuffix("json") && !type.hasSuffix("xml")
}

/// 看文件开头认出是什么音频，认不出时为空
nonisolated func audioExtension(startingWith start: Data) -> String? {
    let bytes = [UInt8](start.prefix(12))
    func reads(_ word: String, at offset: Int = 0) -> Bool { bytes.dropFirst(offset).starts(with: word.utf8) }
    if reads("fLaC") { return "flac" }
    if reads("ID3") { return "mp3" }
    if reads("ftyp", at: 4) || reads("moof", at: 4) { return "m4a" }
    if reads("OggS") { return "ogg" }
    if reads("RIFF"), reads("WAVE", at: 8) { return "wav" }
    guard bytes.count > 1, bytes[0] == 0xff else { return nil }
    return bytes[1] & 0xf6 == 0xf0 ? "aac" : bytes[1] & 0xe0 == 0xe0 ? "mp3" : nil
}

/// 单个文件的缓存内容。只在 `StreamCache.queue` 上访问
nonisolated final class CacheEntry {
    struct Info: Codable {
        var key: String
        var fileName: String
        var contentLength: Int64?
        var mimeType: String?
        var ranges = ByteRanges()
        /// 文件头已经检查并修正过
        var isHeadReady = false
    }

    /// 文件头统一先取这么多
    static let headBytes: Int64 = 64 << 10

    private(set) var info: Info
    let fileURL: URL
    private let infoURL: URL
    private var handle: FileHandle?
    private var unsavedBytes: Int64 = 0
    /// 长度、类型和文件头这些信息改了也要存，就算没有新的声音
    private var isInfoSaved = true
    /// 最后一段也到了时叫一次
    private let onComplete: @Sendable () -> Void
    private var isAnnounced = false

    init(info: Info, directory: URL, onComplete: @escaping @Sendable () -> Void = {}) {
        self.info = info
        self.onComplete = onComplete
        fileURL = directory.appending(path: info.fileName)
        infoURL = directory.appending(path: info.fileName + ".json")
    }

    var isComplete: Bool {
        guard let length = info.contentLength, length > 0, info.isHeadReady else { return false }
        return info.ranges.covers(0..<length)
    }

    func describe(length: Int64?, mimeType: String?) {
        if let length, length > 0, info.contentLength != length {
            // 同一个键的内容长度变了说明平台换了文件，旧数据拼在一起会花音
            if info.contentLength != nil { reset() }
            info.contentLength = length
            isInfoSaved = false
        }
        if info.mimeType == nil, let mimeType {
            info.mimeType = mimeType
            isInfoSaved = false
        }
    }

    /// 已经有的那一段不重写：文件头修正过，盖回原来的，时长又会不对
    func write(_ received: Data, at start: Int64) throws {
        let offset = min(info.ranges.contiguousEnd(from: start), start + Int64(received.count))
        let data = received.dropFirst(Int(offset - start))
        guard !data.isEmpty else { return }
        let file = try openHandle()
        try file.seek(toOffset: UInt64(offset))
        try file.write(contentsOf: data)
        info.ranges.insert(offset..<(offset + Int64(data.count)))
        unsavedBytes += Int64(data.count)
        if unsavedBytes >= 1 << 20 { save() }
        noteComplete()
    }

    private func noteComplete() {
        guard !isAnnounced, isComplete else { return }
        isAnnounced = true
        onComplete()
    }

    func read(at offset: Int64, count: Int) throws -> Data? {
        let file = try openHandle()
        try file.seek(toOffset: UInt64(offset))
        return try file.read(upToCount: count)
    }

    /// 记着有、文件里却读不出来的，不再算有。文件短了一截的话，后面的都没有了。
    /// 坏到文件头时，头也要重新取、重新修正
    func forget(_ range: Range<Int64>) {
        let size = Int64((try? openHandle().seekToEnd()) ?? 0)
        info.ranges.remove(min(range.lowerBound, size)..<(size <= range.lowerBound ? .max : range.upperBound))
        if !info.ranges.covers(0..<min(Self.headBytes, info.contentLength ?? 0)) { info.isHeadReady = false }
        // 补齐以后要再说一次，等着整首歌的那几处才会接着做
        if !isComplete { isAnnounced = false }
        isInfoSaved = false
    }

    /// 文件头到齐后调用一次，把会误导系统的字段改掉
    func prepareHead(length: Int) throws {
        guard !info.isHeadReady else { return }
        if let head = try read(at: 0, count: length) {
            let file = try openHandle()
            for field in Mp4Header.surplusDurations(in: head) {
                try file.seek(toOffset: UInt64(field.lowerBound))
                try file.write(contentsOf: Data(count: field.count))
            }
        }
        info.isHeadReady = true
        isInfoSaved = false
        noteComplete()
    }

    func save() {
        guard unsavedBytes > 0 || !isInfoSaved || !FileManager.default.fileExists(atPath: infoURL.path) else { return }
        unsavedBytes = 0
        isInfoSaved = true
        // 先确保数据落盘再写区间，断电时最多重新下载一小段，不会把空洞当成声音
        try? handle?.synchronize()
        try? JSONEncoder().encode(info).write(to: infoURL, options: .atomic)
    }

    func close() {
        save()
        try? handle?.close()
        handle = nil
    }

    func remove() {
        try? handle?.close()
        handle = nil
        try? FileManager.default.removeItem(at: fileURL)
        try? FileManager.default.removeItem(at: infoURL)
    }

    /// 内容作废，从头再来
    func reset() {
        remove()
        info.ranges = ByteRanges()
        info.contentLength = nil
        info.mimeType = nil
        info.isHeadReady = false
        isAnnounced = false
    }

    private func openHandle() throws -> FileHandle {
        if let handle { return handle }
        if !FileManager.default.fileExists(atPath: fileURL.path) {
            FileManager.default.createFile(atPath: fileURL.path, contents: nil)
            info.ranges = ByteRanges()
            info.isHeadReady = false
        }
        let opened = try FileHandle(forUpdating: fileURL)
        handle = opened
        return opened
    }
}

/// 听过的在线歌曲存在本机，重播和拖动不再走流量；超过上限时先删最久没听的
nonisolated final class StreamCache: @unchecked Sendable {
    /// 缓存、资源加载和网络回调都在这一条队列上，内部状态不需要锁
    let queue = DispatchQueue(label: "moe.ouom.neriplayer.stream", qos: .userInitiated)
    private let directory: URL
    private var open: [String: (entry: CacheEntry, users: Int)] = [:]
    /// 播放器直接打开的完整文件，按文件名记有几处在用
    private var held: [String: Int] = [:]
    private var limitBytes: Int64
    /// 有一首收全了，在 `queue` 上叫
    private let onComplete: @Sendable () -> Void

    init(directory: URL, limitBytes: Int64, onComplete: @escaping @Sendable () -> Void = {}) {
        self.onComplete = onComplete
        self.directory = directory
        self.limitBytes = limitBytes
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    func setLimit(_ bytes: Int64) {
        queue.async {
            self.limitBytes = bytes
            self.trim(to: bytes)
        }
    }

    func acquire(_ source: StreamSource) -> CacheEntry {
        dispatchPrecondition(condition: .onQueue(queue))
        if let existing = open[source.key] {
            open[source.key] = (existing.entry, existing.users + 1)
            return existing.entry
        }
        let entry = load(key: source.key) ?? CacheEntry(
            info: .init(key: source.key, fileName: Self.fileName(source), mimeType: source.mimeType),
            directory: directory, onComplete: onComplete
        )
        open[source.key] = (entry, 1)
        return entry
    }

    func release(_ entry: CacheEntry) {
        dispatchPrecondition(condition: .onQueue(queue))
        guard let existing = open[entry.info.key] else { return }
        if existing.users > 1 {
            open[entry.info.key] = (existing.entry, existing.users - 1)
            return
        }
        open[entry.info.key] = nil
        entry.close()
        touch(entry.fileURL)
        trim(to: limitBytes)
    }

    /// 已经完整缓存时的本地文件，播放和下载都能直接用
    func completeFile(key: String) -> URL? {
        queue.sync { complete(key) }
    }

    private func complete(_ key: String) -> URL? {
        guard let entry = open[key]?.entry ?? load(key: key), entry.isComplete else { return nil }
        open[key]?.entry.save()
        touch(entry.fileURL)
        return entry.fileURL
    }

    /// 播放时用的完整文件。握着它的时候不会被清理掉
    final class Hold: Sendable {
        let key: String
        let url: URL
        private let onRelease: @Sendable () -> Void

        fileprivate init(key: String, url: URL, onRelease: @escaping @Sendable () -> Void) { (self.key, self.url, self.onRelease) = (key, url, onRelease) }
        deinit { onRelease() }
    }

    func hold(key: String) -> Hold? {
        queue.sync {
            guard let url = complete(key) else { return nil }
            let name = url.lastPathComponent
            held[name, default: 0] += 1
            return Hold(key: key, url: url) { [weak self] in
                guard let self else { return }
                queue.async {
                    guard let users = self.held[name] else { return }
                    self.held[name] = users > 1 ? users - 1 : nil
                }
            }
        }
    }

    private var busy: Set<String> { Set(open.values.map { $0.entry.fileURL.lastPathComponent }).union(held.keys) }

    /// 缓存下来的文件放不了，删掉，下次重新下载
    func discard(key: String) {
        queue.async {
            guard self.open[key] == nil, let entry = self.load(key: key) else { return }
            self.delete(entry.fileURL)
        }
    }

    /// 只为听一遍取来的，别处没有在用就删掉
    func drop(key: String) {
        queue.async {
            guard self.open[key] == nil, let entry = self.load(key: key), self.held[entry.fileURL.lastPathComponent] == nil else { return }
            self.delete(entry.fileURL)
        }
    }

    /// 磁盘满了，把没在用的缓存都让出来
    func makeRoom() {
        dispatchPrecondition(condition: .onQueue(queue))
        trim(to: 0)
    }

    func usedBytes() async -> Int64 {
        await withCheckedContinuation { continuation in
            queue.async { continuation.resume(returning: self.files().reduce(0) { $0 + $1.size }) }
        }
    }

    /// 清掉时能腾出多少：最近听的 `kept` 首和正在用的不算
    func clearableBytes(keeping kept: Int) async -> Int64 {
        await withCheckedContinuation { continuation in
            queue.async { continuation.resume(returning: self.clearable(keeping: kept).reduce(0) { $0 + $1.size }) }
        }
    }

    /// 留下最近听的 `kept` 首
    func clear(keeping kept: Int = 0) async {
        await withCheckedContinuation { continuation in
            queue.async {
                for file in self.clearable(keeping: kept) { self.delete(file.url) }
                continuation.resume()
            }
        }
    }

    private func clearable(keeping kept: Int) -> [StoredFile] {
        let busy = busy
        let latest = kept > 0 ? files().sorted { $0.usedAt > $1.usedAt } : files()
        return latest.dropFirst(kept).filter { !busy.contains($0.url.lastPathComponent) }
    }

    // MARK: -

    private struct StoredFile {
        var url: URL
        var size: Int64
        var usedAt: Date
    }

    private static func baseName(_ key: String) -> String {
        SHA256.hash(data: Data(key.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
    }

    private static func fileName(_ source: StreamSource) -> String {
        // 扩展名来自平台返回值，只留字母数字，防止拼出别的路径
        let suffix = source.fileExtension.lowercased().filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
        return baseName(source.key) + "." + (suffix.isEmpty ? "mp3" : suffix)
    }

    private func load(key: String) -> CacheEntry? {
        let prefix = Self.baseName(key)
        guard
            let names = try? FileManager.default.contentsOfDirectory(atPath: directory.path),
            let name = names.first(where: { $0.hasPrefix(prefix) && $0.hasSuffix(".json") }),
            let data = try? Data(contentsOf: directory.appending(path: name)),
            let info = try? JSONDecoder().decode(CacheEntry.Info.self, from: data),
            info.key == key,
            FileManager.default.fileExists(atPath: directory.appending(path: info.fileName).path)
        else { return nil }
        return CacheEntry(info: info, directory: directory, onComplete: onComplete)
    }

    private func files() -> [StoredFile] {
        let keys: Set<URLResourceKey> = [.totalFileAllocatedSizeKey, .contentModificationDateKey]
        let urls = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: Array(keys))) ?? []
        return urls.filter { $0.pathExtension != "json" }.map { url in
            let values = try? url.resourceValues(forKeys: keys)
            return StoredFile(
                url: url,
                size: Int64(values?.totalFileAllocatedSize ?? 0),
                usedAt: values?.contentModificationDate ?? .distantPast
            )
        }
    }

    private func touch(_ url: URL) {
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
    }

    private func delete(_ url: URL) {
        try? FileManager.default.removeItem(at: url)
        try? FileManager.default.removeItem(at: url.appendingPathExtension("json"))
    }

    private func trim(to limit: Int64) {
        let stored = files()
        var total = stored.reduce(0) { $0 + $1.size }
        guard total > limit else { return }
        let busy = busy
        for file in stored.sorted(by: { $0.usedAt < $1.usedAt }) where !busy.contains(file.url.lastPathComponent) {
            delete(file.url)
            total -= file.size
            if total <= limit { return }
        }
    }
}

/// 让核心知道哪些歌不用联网也能放
nonisolated final class CachedAudio: NSObject, AudioFiles {
    private let cache: StreamCache

    init(_ cache: StreamCache) { self.cache = cache }

    func isComplete(cacheKey: String) -> Bool { cache.completeFile(key: cacheKey) != nil }
}
