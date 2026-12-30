import NeriCore
import UIKit
import os

/// 批量补歌词和封面时读写文件的那一半，挑选和进度在核心里
nonisolated final class CurationRunner: CurationFiles, @unchecked Sendable {
    private let core: MusicCore
    private let local: LocalLibrary
    /// 开始之前查好每首歌的文件在哪，几千首时不用一首一首去问
    private let targets = OSAllocatedUnfairLock<[String: SongFileWriter.Target]>(initialState: [:])
    private let folders = OSAllocatedUnfairLock<[URL: URL?]>(initialState: [:])
    /// 分析的是哪一份文件。写之前被换成别的歌时，挑好的歌词和封面就不是它的了
    private let inspected = OSAllocatedUnfairLock<[String: String]>(initialState: [:])
    private let onFinish: @MainActor @Sendable (Int, Int) -> Void
    private static let scratch = URL.cachesDirectory.appending(path: "curation", directoryHint: .isDirectory)

    init(core: MusicCore, local: LocalLibrary, onFinish: @escaping @MainActor @Sendable (Int, Int) -> Void) {
        self.core = core
        self.local = local
        self.onFinish = onFinish
    }

    func use(_ files: [String: SongFileWriter.Target]) { targets.withLock { $0 = files } }

    private func target(_ song: Song) -> SongFileWriter.Target? { targets.withLock { $0[song.key] } }

    private static func stamp(of url: URL) -> String {
        let (size, modified) = LocalScanner.stamp(of: url)
        return "\(size):\(modified)"
    }

    func inspect(song: Song, done: @escaping (EmbeddedAssets?) -> Void) {
        guard let url = target(song)?.url else { return done(nil) }
        run(done) {
            self.inspected.withLock { $0[song.key] = Self.stamp(of: url) }
            guard let found = try? AudioTags.embedded(in: url) else { return nil }
            let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            return EmbeddedAssets(lyricBytes: Int32(found.lyricBytes), coverBytes: Int32(found.coverBytes), fileBytes: Int64(size), fileExtension: url.pathExtension.lowercased())
        }
    }

    func sidecarLyrics(song: Song, done: @escaping (String?) -> Void) {
        guard let url = target(song)?.url else { return done(nil) }
        run(done) { LocalScanner.sidecar(of: url) }
    }

    func folderCover(song: Song, done: @escaping (String?) -> Void) {
        // 下载的歌都放在同一个文件夹里，那里的图不属于哪一首
        guard let target = target(song), !target.isDownload else { return done(nil) }
        run(done) { self.cover(in: target.url.deletingLastPathComponent())?.absoluteString }
    }

    private func cover(in folder: URL) -> URL? {
        if let known = folders.withLock({ $0[folder] }) { return known }
        let names = ["cover", "folder", "front"], types: Set<String> = ["jpg", "jpeg", "png", "webp", "heic"]
        let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
        let pictures = Dictionary(files.filter { types.contains($0.pathExtension.lowercased()) }.map { ($0.deletingPathExtension().lastPathComponent.lowercased(), $0) }) { first, _ in first }
        let found = names.lazy.compactMap { pictures[$0] }.first
        folders.withLock { $0[folder] = .some(found) }
        return found
    }

    func prepareCover(reference: String, maxEdge: Int32, done: @escaping (PreparedCover?) -> Void) {
        run(done) {
            let limit = maxEdge > 0 ? Int(maxEdge) : 4096
            let source: Data? = if let url = URL(string: reference), url.isFileURL { try? Data(contentsOf: url) } else { await ImagePipeline.shared.data(reference, pixels: maxEdge > 0 ? limit : 2160) }
            guard let source, let image = await ImagePipeline.decode(source, pixels: limit), let bitmap = image.cgImage else { return nil }
            // 要原图时，能直接放进标签的就不再压一遍
            let isPlain = source.starts(with: [0xff, 0xd8, 0xff]) || source.starts(with: [0x89, 0x50, 0x4e, 0x47])
            guard let data = maxEdge == 0 && isPlain ? source : image.jpegData(compressionQuality: 0.9) else { return nil }
            let file = Self.scratch.appending(path: "\(UUID().uuidString).jpg")
            do {
                try FileManager.default.createDirectory(at: Self.scratch, withIntermediateDirectories: true)
                try data.write(to: file)
            } catch { return nil }
            return PreparedCover(reference: file.absoluteString, bytes: Int32(data.count), width: Int32(bitmap.width), height: Int32(bitmap.height))
        }
    }

    func write(song: Song, tags: [FileTag], cover: String?, done: @escaping (KotlinBoolean) -> Void) {
        guard let target = target(song) else { return done(false) }
        let fields = tags.map { AudioTags.Field(name: $0.name, value: $0.value) }
        run(done) {
            // 用户核对结果期间可能移动或换掉了文件，分析时的路径不能直接写
            var destination = target.url
            if !target.isDownload {
                guard let current = try? await self.local.unchangedFile(for: song) else { return false }
                destination = current
            }
            let file = destination, before = Self.stamp(of: file)
            if let seen = self.inspected.withLock({ $0[song.key] }), seen != before { return false }
            var picture: Data?
            if let cover {
                guard let url = URL(string: cover), let data = try? Data(contentsOf: url) else { return false }
                picture = data
                guard await Self.keepOriginalCover(of: song.key, from: destination) else { return false }
                if !target.isDownload {
                    guard let current = try? await self.local.unchangedFile(for: song), current == destination else { return false }
                }
            }
            do {
                guard try AudioTags.write(fields, cover: picture, to: file, keepsRest: true, isSame: { Self.stamp(of: file) == before }) else { return false }
                // 文件是自己改的，后面哪一步没成再来一次时，不能当成被换过
                let written = Self.stamp(of: file)
                self.inspected.withLock { $0[song.key] = written }
                if target.isDownload {
                    let size = try target.url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
                    try await self.core.setDownloadSize(key: song.key, bytes: Int64(size))
                }
                return true
            } catch {
                AppLog.app.error("writing tags failed: \(error.localizedDescription, privacy: .public)")
                return false
            }
        }
    }

    /// 只留第一次的那张，后来再换都是自己选的。返回 false 表示没留成，这时不能盖掉它
    private static func keepOriginalCover(of key: String, from url: URL) async -> Bool {
        let file = LocalLibrary.covers.appending(path: LocalLibrary.originalCover(of: key) + ".jpg")
        guard !FileManager.default.fileExists(atPath: file.path) else { return true }
        // 文件里明明有一张却没读出来，换掉就再也找不回了
        guard let data = await LocalScanner.artwork(at: url) else { return (try? AudioTags.embedded(in: url)?.coverBytes ?? 0) == 0 }
        do {
            try FileManager.default.createDirectory(at: LocalLibrary.covers, withIntermediateDirectories: true)
            try data.write(to: file, options: .atomic)
            return true
        } catch {
            AppLog.app.error("keeping the original cover failed: \(error.localizedDescription, privacy: .public)")
            return false
        }
    }

    func finished(applied: Int32, failed: Int32) {
        Task { @MainActor in onFinish(Int(applied), Int(failed)) }
    }

    func clear() {
        folders.withLock { $0 = [:] }
        inspected.withLock { $0 = [:] }
        try? FileManager.default.removeItem(at: Self.scratch)
    }

    /// 核心在后台线程上等结果，回调从哪个线程来都行
    private func run<Value>(_ done: @escaping (Value) -> Void, _ work: @escaping @Sendable () async -> Value) {
        nonisolated(unsafe) let done = done
        Task.detached(priority: .utility) { done(await work()) }
    }
}
