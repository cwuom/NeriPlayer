import AVFoundation
import CryptoKit
import NeriCore
import Observation
import UIKit
import UniformTypeIdentifiers

/// 本地歌曲：用户导入或通过“文件”应用拷进来的音频，都在应用的文稿目录下
@Observable
final class LocalLibrary {
    private(set) var isScanning = false
    /// 导入进度，nil 表示没有在导入
    private(set) var importing: (done: Int, total: Int)?

    @ObservationIgnored private let core: MusicCore
    let root: URL
    @ObservationIgnored private var scanTask: Task<Int, any Error>?

    nonisolated static let documents = URL.documentsDirectory
    nonisolated static let covers = URL.applicationSupportDirectory.appending(path: "covers", directoryHint: .isDirectory)
    nonisolated static let coverScheme = "local-cover:"
    /// 单独选一首歌时，旁边的歌词不会跟着拷进来，要能和歌一起选
    static let importTypes: [UTType] = [.audio, .folder] + [UTType(filenameExtension: "lrc")].compactMap(\.self)

    init(core: MusicCore, root: URL = LocalLibrary.documents) {
        self.core = core
        self.root = root
    }

    /// 返回新增或更新的数量
    @discardableResult
    func scan() async throws -> Int {
        if let scanTask { return try await scanTask.value }
        isScanning = true
        let task = Task {
            // 在这里收尾，等它的人醒来时一定已经不在扫了，再扫就是新的一遍
            defer {
                scanTask = nil
                isScanning = false
            }
            let known = try await core.localFileStamps()
            let found = await LocalScanner.scan(root: root, covers: Self.covers, known: known)
            let unread = Set(found.unreadSizes.map { KotlinLong(value: $0) })
            // 每次回到前台都会扫，没有变化就别惊动曲库
            if found.changed.isEmpty, found.paths.isSuperset(of: known.keys), try await !core.hasSettledFiles(unreadSizes: unread).boolValue { return 0 }
            try await core.syncLocalFiles(changed: found.changed, existingPaths: found.paths, unreadSizes: unread)
            return found.changed.count
        }
        scanTask = task
        return try await task.value
    }

    /// 把选中的文件或文件夹拷进文稿目录，再扫描一次，返回新增数量和这次选中的歌。
    /// `arePicked` 表示是选择器拷到临时目录的，进了文稿目录就不用再留。一起选的歌词跟着同名的歌走
    func importFiles(_ picked: [URL], arePicked: Bool = false) async throws -> (added: Int, songs: [Song]) {
        let target = root.appending(path: "Music", directoryHint: .isDirectory), urls = picked.filter { !LocalScanner.isLyric($0) }
        importing = (0, urls.count)
        defer { importing = nil }
        var paths: [String] = []
        // 有一个没拷全，别的照样拷，拷进来的也要出现在曲库里，最后再说缺了
        var failure: (any Error)?
        for (index, url) in urls.enumerated() {
            do { paths += try await LocalScanner.copy(url, into: target) } catch { failure = failure ?? error }
            importing = (index + 1, urls.count)
        }
        if arePicked { await PickedFile.discard(picked) }
        // 正在跑的扫描可能已经走过了这个文件夹，等它结束再扫一遍
        _ = try? await scanTask?.value
        let added = try await scan()
        if let failure { throw failure }
        let songs = Dictionary(try await core.localSongs().map { ($0.relativePath ?? "", $0) }) { first, _ in first }
        return (added, paths.compactMap { songs["Music/\($0)"] })
    }

    /// `seen` 是列出这些歌时各个位置上的文件，键是相对路径
    func delete(_ songs: [Song], seen: [String: String]) async throws {
        let isComplete = try await deleteFiles(songs, seen: seen, after: scanTask)
        // 正在跑的扫描开头就列好了清单，会把刚删的又写回来，等它结束再扫
        _ = try? await scanTask?.value
        try await scan()
        // 列表已经换成文件现在的内容，用户看过还想删，再删一次就行
        if !isComplete { throw CocoaError(.fileReadCorruptFile) }
    }

    /// 返回 false 表示有文件已经不是用户看到的那份，没有删它
    @discardableResult
    func deleteFiles(_ songs: [Song], seen: [String: String], after scan: Task<Int, any Error>?) async throws -> Bool {
        // 文件可能刚被移动，扫描或查询失败时不能按旧路径删除
        _ = try await scan?.value
        let files = try await registeredFiles(for: songs)
        try Task.checkCancellation()
        guard !files.values.contains(where: \.path.isEmpty) else { throw CocoaError(.fileReadCorruptFile) }
        // 问要不要删的时候也可能扫到同一个位置换了内容，编号不变，歌已经是另一首
        let same = songs.compactMap { song in files[song.key].flatMap { file in song.relativePath.flatMap { seen[$0] } == file.stamp ? file : nil } }
        let isComplete = try await LocalScanner.remove(same.map { ($0.path, $0.stamp) }, under: root)
        return isComplete && same.count == files.count
    }

    func registeredFiles(for songs: [Song]) async throws -> [String: KnownFile] {
        let keys = songs.filter { !$0.isRemote }.map(\.key)
        guard !keys.isEmpty else { return [:] }
        _ = try await scanTask?.value
        return try await core.localFiles(keys: keys)
    }

    func registeredFile(for song: Song) async throws -> URL? {
        guard let path = try await registeredFiles(for: [song])[song.key]?.path, !path.isEmpty else { return nil }
        return root.appending(path: path)
    }

    /// 音频文件里自带的封面，全屏看图时用；`saveCover` 存下来的那份缩小过。换过的封面不从文件里取。
    /// 图再大也只解到 2048 像素，太大的就看存下来的那份
    func embeddedCover(of song: Song) async -> UIImage? {
        guard song.coverUrl?.wholeMatch(of: /local-cover:[0-9a-f]+\.jpg/) != nil, let file = try? await registeredFile(for: song) else { return nil }
        guard let data = await LocalScanner.artwork(at: file), data.count <= 16 << 20 else { return nil }
        return await ImagePipeline.decode(data, pixels: 2048)
    }

    /// 要改写的文件，只在内容还是登记时的那份才返回。对不上时先扫描：只是挪了位置就跟过去，
    /// 原地换了内容就报错，免得把这首歌的信息写进另一首。`stamp` 是用户开始改的时候那份文件的
    func unchangedFile(for song: Song, since stamp: String? = nil) async throws -> URL? {
        guard let known = try await registeredFiles(for: [song])[song.key], !known.path.isEmpty else { return nil }
        guard stamp == nil || stamp == known.stamp else { throw CocoaError(.fileReadCorruptFile) }
        if holds(known) { return root.appending(path: known.path) }
        try await scan()
        guard let found = try await registeredFiles(for: [song])[song.key], !found.path.isEmpty else { return nil }
        guard found.stamp == known.stamp, holds(found) else { throw CocoaError(.fileReadCorruptFile) }
        return root.appending(path: found.path)
    }

    /// 位置上还是登记时的那个文件
    private func holds(_ file: KnownFile) -> Bool { LocalScanner.isUnchanged(root.appending(path: file.path), since: file.stamp) }

    nonisolated static func coverURL(_ reference: String) -> URL? {
        guard reference.hasPrefix(coverScheme) else { return nil }
        return covers.appending(path: String(reference.dropFirst(coverScheme.count)))
    }

    /// 自己给歌曲挑的封面，返回可以直接存进歌曲信息的引用
    @concurrent
    nonisolated static func storeCover(_ data: Data) async -> String? {
        try? FileManager.default.createDirectory(at: covers, withIntermediateDirectories: true)
        return await LocalScanner.saveCover(data, name: "edit-\(UUID().uuidString)", in: covers).map { coverScheme + $0 }
    }

    /// 换掉文件里的封面之前，把原来那张留一份，编辑歌曲信息时可以换回去
    nonisolated static func originalCover(of key: String) -> String {
        "original-\(SHA256.hash(data: Data(key.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined())"
    }

    /// 内嵌歌词或同名 .lrc 文件
    func lyrics(for song: Song) async -> LyricTexts? {
        if let url = try? await registeredFile(for: song) { return await LocalScanner.lyrics(at: url) }
        guard let url = try? await hiddenFile(for: song) else { return nil }
        return await LocalScanner.lyrics(at: url)
    }

    /// 下载的歌的文件在哪里，由下载那边告诉
    @ObservationIgnored var downloaded: ((Song) async -> URL?)?

    /// 下载的歌文件里也带着歌词。平台上的更全，没找到时才用它，断着网、清过缓存也还看得到
    func downloadedLyrics(for song: Song) async -> LyricTexts? {
        guard song.isRemote, let url = await downloaded?(song), let kept = await LocalScanner.lyrics(at: url) else { return nil }
        // 以前下载的没有写是哪家的，网易云的歌大多就是它自己的
        let source = (try? AudioTags.lyricSource(in: url)).flatMap { name in LyricSource.entries.first { $0.name == name } } ?? (song.platform == .netease ? .netease : nil)
        return LyricTexts(lyric: kept.lyric, translation: kept.translation, romanization: kept.romanization, source: source)
    }

    /// 先按平时的办法取，平台上没有、或者连不上时，改用下载的文件里带的那份
    func withLyrics<Found>(of song: Song, isMissing: (Found) -> Bool, load: (LyricTexts?) async throws -> Found) async throws -> Found {
        do {
            let found = try await load(await lyrics(for: song))
            guard isMissing(found), let kept = await downloadedLyrics(for: song) else { return found }
            return try await load(kept)
        } catch {
            guard !error.isCancellation, !Task.isCancelled, let kept = await downloadedLyrics(for: song), !kept.lyric.isEmpty else { throw error }
            return try await load(kept)
        }
    }

    /// 从“本地文件”里移走的歌还能在别的歌单里播放。只读歌词时用，改文件仍然要求有登记
    private func hiddenFile(for song: Song) async throws -> URL? {
        guard !song.isRemote, let hidden = try await core.hiddenFile(key: song.key) else { return nil }
        // 位置上换了别的文件就不读，免得显示另一首歌的歌词
        return holds(hidden) ? root.appending(path: hidden.path) : nil
    }
}

/// 扫描和读标签都在后台做，不占主线程
nonisolated enum LocalScanner {
    struct Result: Sendable {
        var changed: [LocalFile] = []
        var paths: Set<String> = []
        /// 新见到却没读出来的文件有多大，0 是连大小都不知道
        var unreadSizes: Set<Int64> = []
    }

    private static let extensions: Set<String> = ["mp3", "m4a", "aac", "flac", "wav", "aif", "aiff", "caf", "mp4", "opus", "ogg", "ac3", "eac3"]

    static func stamp(of url: URL) -> (size: Int64, modified: Int64) {
        var url = url
        // 同一个 URL 会记着上次问到的
        url.removeAllCachedResourceValues()
        let values = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
        return (Int64(values?.fileSize ?? 0), Int64((values?.contentModificationDate?.timeIntervalSince1970 ?? 0) * 1000))
    }

    @concurrent
    static func scan(root: URL, covers: URL, known: [String: String]) async -> Result {
        try? FileManager.default.createDirectory(at: covers, withIntermediateDirectories: true)
        var result = Result()
        var pending: [(url: URL, path: String, size: Int64, modified: Int64)] = []
        let base = root.standardizedFileURL.path + "/"
        let (files, unread) = audioFiles(under: root)
        // 挪了位置的歌可能就在没读到的文件夹里，还要接着等
        if !unread.isEmpty { result.unreadSizes.insert(0) }
        // 有文件夹没读到时，不能把里面的歌都当成删掉了
        for folder in unread {
            let path = folder.standardizedFileURL.path + "/"
            result.paths.formUnion(path.hasPrefix(base) && path != base ? known.keys.filter { (base + $0 + "/").hasPrefix(path) } : Array(known.keys))
        }
        for url in files {
            let path = url.standardizedFileURL.path
            guard path.hasPrefix(base) else { continue }
            let relative = String(path.dropFirst(base.count))
            // 下载的歌有自己的记录
            guard !relative.hasPrefix(DownloadManager.folderName + "/") else { continue }
            let (size, modified) = stamp(of: url)
            // 还在往里拷的文件大小是 0，先留着原来的记录，拷完再读
            guard size > 0 else {
                if known[relative] != nil { result.paths.insert(relative) } else if modified == 0 { result.unreadSizes.insert(0) }
                continue
            }
            result.paths.insert(relative)
            if known[relative] != "\(size):\(modified)" { pending.append((url, relative, size, modified)) }
        }
        // 同时读四个文件，再多只会互相抢磁盘
        await withTaskGroup(of: (size: Int64, song: LocalFile?).self) { group in
            var iterator = pending.makeIterator()
            func addNext() {
                guard let file = iterator.next() else { return }
                group.addTask {
                    guard let (song, tags) = await readSong(file.url, relativePath: file.path, covers: covers) else { return (file.size, nil) }
                    return (file.size, LocalFile(
                        song: song, relativePath: file.path, sizeBytes: file.size, modifiedAt: file.modified,
                        albumArtist: tags.albumArtist, year: Int32(clamping: tags.year)
                    ))
                }
            }
            for _ in 0..<4 { addNext() }
            for await file in group {
                if let song = file.song { result.changed.append(song) } else { result.unreadSizes.insert(file.size) }
                addNext()
            }
        }
        return result
    }

    /// `unread` 是读不了的文件夹，里面有什么不知道
    private static func audioFiles(under root: URL) -> (files: [URL], unread: [URL]) {
        var unread: [URL] = []
        guard let walker = FileManager.default.enumerator(
            at: root, includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey],
            options: [.skipsHiddenFiles, .skipsPackageDescendants],
            errorHandler: { url, _ in
                unread.append(url)
                return true
            }
        ) else { return ([], [root]) }
        let files = walker.compactMap { $0 as? URL }.filter { extensions.contains($0.pathExtension.lowercased()) }
        return (files, unread)
    }

    static func isUnchanged(_ url: URL, since stamp: String) -> Bool {
        let current = Self.stamp(of: url)
        return stamp == "\(current.size):\(current.modified)"
    }

    static func remove(_ url: URL) throws {
        var folders: [URL: Neighbors] = [:]
        try remove(url, beside: &folders)
    }

    /// 返回 false 表示有的文件在登记之后被换过，没有删它。一次可能删几百首，不能占着界面
    @concurrent
    static func remove(_ files: [(path: String, stamp: String)], under root: URL) async throws -> Bool {
        var folders: [URL: Neighbors] = [:]
        var isComplete = true
        for file in files {
            let url = root.appending(path: file.path)
            // 文件已经不在的照样要清理旁边的歌词
            if isUnchanged(url, since: file.stamp) || !FileManager.default.fileExists(atPath: url.path) { try remove(url, beside: &folders) } else { isComplete = false }
        }
        return isComplete
    }

    /// 删掉一首歌和旁边的歌词。歌词靠文件名认歌，留着会被以后同名的歌拿去用；还有别的同名音频时留给它。
    /// 文件已经不在时不算出错，记录照样要清理
    private static func remove(_ url: URL, beside folders: inout [URL: Neighbors]) throws {
        let manager = FileManager.default
        let folder = url.deletingLastPathComponent(), lyric = url.deletingPathExtension().appendingPathExtension("lrc")
        if manager.fileExists(atPath: url.path) { try manager.removeItem(at: url) }
        folders[folder]?.remove(url)
        guard manager.fileExists(atPath: lyric.path) else { return }
        let neighbors = try folders[folder] ?? Neighbors(in: folder)
        folders[folder] = neighbors
        if !neighbors.hasTwin(url) { try manager.removeItem(at: lyric) }
    }

    /// 一个文件夹里有哪些音频，按去掉后缀的名字归在一起。一次导入、删除很多首时只列一遍，加进来的、删掉的自己记上
    private struct Neighbors {
        private var files: [String: Set<String>] = [:]

        init(in folder: URL) throws {
            for file in try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil) { add(file) }
        }

        mutating func add(_ file: URL) {
            guard LocalScanner.extensions.contains(file.pathExtension.lowercased()) else { return }
            files[file.deletingPathExtension().lastPathComponent, default: []].insert(file.lastPathComponent)
        }

        mutating func remove(_ file: URL) { files[file.deletingPathExtension().lastPathComponent]?.remove(file.lastPathComponent) }

        /// 旁边有没有名字一样、格式不同的另一首。它们会用到同一个歌词文件
        func hasTwin(_ file: URL) -> Bool {
            files[file.deletingPathExtension().lastPathComponent, default: []].contains { $0 != file.lastPathComponent }
        }
    }

    /// 返回拷进来的音频相对 folder 的路径
    @concurrent
    static func copy(_ url: URL, into folder: URL) async throws -> [String] {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let manager = FileManager.default
        try manager.createDirectory(at: folder, withIntermediateDirectories: true)
        var coordinationError: NSError?
        var failure: (any Error)?
        var placed: [String] = []
        // iCloud 里没下载到本机的文件，协调读取会先把它拉下来
        NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: &coordinationError) { source in
            do {
                let isDirectory = (try? source.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) ?? false
                let (files, unread) = isDirectory ? audioFiles(under: source) : ([source], [])
                let parent = isDirectory ? folder.appending(path: source.lastPathComponent, directoryHint: .isDirectory) : folder
                try manager.createDirectory(at: parent, withIntermediateDirectories: true)
                var neighbors: Neighbors?
                for file in files {
                    do {
                        let name = try place(file, lyric: lyric(beside: file), in: parent, beside: &neighbors)
                        placed.append(isDirectory ? "\(parent.lastPathComponent)/\(name)" : name)
                    } catch { failure = failure ?? error }
                }
                // 读得到的都拷进来了，但要让人知道还缺一部分
                if !unread.isEmpty { failure = failure ?? CocoaError(.fileReadUnknown) }
            } catch { failure = error }
        }
        if let error = coordinationError ?? failure { throw error }
        return placed
    }

    /// 文件夹的名字也可能以 .lrc 结尾，里面的歌照样要导入
    static func isLyric(_ url: URL) -> Bool {
        url.pathExtension.lowercased() == "lrc" && (try? url.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) != true
    }

    /// 要导入的歌旁边的歌词。真机上的文件名分大小写，从别处来的常写成 .LRC，拷进来以后都叫 .lrc
    private static func lyric(beside song: URL) -> URL? {
        ["lrc", "LRC", "Lrc"].map { song.deletingPathExtension().appendingPathExtension($0) }.first { FileManager.default.fileExists(atPath: $0.path) }
    }

    /// 内容一样当作已经导入过；同名但内容不同就改名，不覆盖用户的文件。
    /// 歌词靠文件名认歌，要跟着歌曲的新名字走；那个名字下已经有别的歌词，或者歌词是另一首的，也再换一个
    private static func place(_ file: URL, lyric: URL?, in folder: URL, beside neighbors: inout Neighbors?) throws -> String {
        let manager = FileManager.default
        let name = file.deletingPathExtension().lastPathComponent
        var target = folder.appending(path: file.lastPathComponent)
        var suffix = 2
        var sidecar: URL { target.deletingPathExtension().appendingPathExtension("lrc") }
        func addLyric() {
            if let lyric, !manager.fileExists(atPath: sidecar.path) { try? manager.copyItem(at: lyric, to: sidecar) }
        }
        /// 这个名字的歌词能不能给它用
        func fits() throws -> Bool {
            let isTaken = manager.fileExists(atPath: sidecar.path)
            if let lyric, isTaken { return manager.contentsEqual(atPath: lyric.path, andPath: sidecar.path) }
            if lyric == nil, !isTaken { return true }
            let known = try neighbors ?? Neighbors(in: folder)
            neighbors = known
            return !known.hasTwin(target)
        }
        while true {
            if manager.fileExists(atPath: target.path) {
                if manager.contentsEqual(atPath: target.path, andPath: file.path) {
                    addLyric()
                    return target.lastPathComponent
                }
            } else if try fits() { break }
            target = folder.appending(path: "\(name) \(suffix).\(file.pathExtension)")
            suffix += 1
        }
        try manager.copyItem(at: file, to: target)
        neighbors?.add(target)
        addLyric()
        return target.lastPathComponent
    }

    private static func readSong(_ url: URL, relativePath: String, covers: URL) async -> (Song, AlbumTags)? {
        let asset = AVURLAsset(url: url, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])
        guard let (duration, playable, metadata) = try? await asset.load(.duration, .isPlayable, .metadata), playable else { return nil }
        let identifier = SHA256.hash(data: Data(relativePath.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
        let fallback = url.deletingPathExtension().lastPathComponent
        let guess = splitFileName(fallback)
        let title = await text(.commonKeyTitle, in: metadata) ?? guess.title
        let artist = await text(.commonKeyArtist, in: metadata) ?? guess.artist
        let album = await text(.commonKeyAlbumName, in: metadata) ?? ""
        let coverName = await saveCover(await artwork(in: metadata, of: url), name: identifier, in: covers)
        let tags = await AlbumTags.read(from: metadata)
        let song = Song(
            platform: .local, id: identifier, title: title, artist: artist, album: album,
            durationMs: duration.isNumeric ? Int64(duration.seconds * 1000) : 0,
            coverUrl: coverName.map { "local-cover:\($0)" },
            artists: [], albumId: nil, partId: 0, relativePath: relativePath, subtitle: nil, requiresMembership: false,
            albumPosition: tags.position, badges: [], blockedReason: nil
        )
        return (song, tags)
    }

    private static func artwork(in metadata: [AVMetadataItem], of url: URL) async -> Data? {
        for item in metadata where item.commonKey == .commonKeyArtwork {
            if let data = try? await item.load(.dataValue) { return data }
        }
        return url.pathExtension.lowercased() == "flac" ? FlacPicture.read(from: url) : nil
    }

    /// 文件里带着的封面，原样取出来
    @concurrent
    static func artwork(at url: URL) async -> Data? {
        guard let metadata = try? await AVURLAsset(url: url).load(.metadata) else { return nil }
        return await artwork(in: metadata, of: url)
    }

    /// 文件里写着的歌名和歌手。有好几位歌手时只读得到第一位，和扫描时一样
    @concurrent
    static func labels(at url: URL) async -> (title: String?, artist: String?) {
        guard let metadata = try? await AVURLAsset(url: url).load(.metadata) else { return (nil, nil) }
        return (await text(.commonKeyTitle, in: metadata), await text(.commonKeyArtist, in: metadata))
    }

    /// 歌曲旁边的 .lrc
    static func sidecar(of url: URL) -> String? {
        (try? Data(contentsOf: url.deletingPathExtension().appendingPathExtension("lrc"))).flatMap(decodeText)
    }

    private static func text(_ key: AVMetadataKey, in metadata: [AVMetadataItem]) async -> String? {
        for item in metadata where item.commonKey == key {
            let value = try? await item.load(.stringValue)?.trimmingCharacters(in: .whitespacesAndNewlines)
            if let value, !value.isEmpty { return value }
        }
        return nil
    }

    /// 没有标签的文件大多叫“歌手 - 歌名”
    static func splitFileName(_ name: String) -> (title: String, artist: String) {
        let parts = name.components(separatedBy: " - ")
        guard parts.count >= 2, !parts[0].isEmpty else { return (name, "") }
        return (parts.dropFirst().joined(separator: " - "), parts[0])
    }

    /// 存成适合屏幕的尺寸，原图常有好几兆
    static func saveCover(_ data: Data?, name: String, in folder: URL) async -> String? {
        guard let data, let image = await ImagePipeline.decode(data, pixels: 1080), let jpeg = image.jpegData(compressionQuality: 0.88) else { return nil }
        let file = "\(name).jpg"
        do {
            try jpeg.write(to: folder.appending(path: file), options: .atomic)
            return file
        } catch { return nil }
    }

    @concurrent
    static func lyrics(at url: URL) async -> LyricTexts? {
        if let text = sidecar(of: url) { return LyricTexts(lyric: text) }
        let own = try? AudioTags.lyrics(in: url)
        guard let lyric = if let original = own?.original { original } else { await plainLyrics(at: url) } else { return nil }
        return LyricTexts(lyric: lyric, translation: own?.translation ?? "", romanization: own?.romanization ?? "")
    }

    /// 哪个播放器都会写的那一项
    private static func plainLyrics(at url: URL) async -> String? {
        let asset = AVURLAsset(url: url)
        if let text = try? await asset.load(.lyrics), !text.isEmpty { return text }
        guard let metadata = try? await asset.load(.metadata) else { return nil }
        for item in metadata {
            let name = item.identifier?.rawValue.uppercased() ?? ""
            guard name.hasSuffix("/LYRICS") || name.hasSuffix("/UNSYNCEDLYRICS") || name.hasSuffix("/USLT") else { continue }
            if let text = try? await item.load(.stringValue), !text.isEmpty { return text }
        }
        return nil
    }

    /// 老歌词文件常见 GBK 编码
    static func decodeText(_ data: Data) -> String? {
        if let text = String(data: data, encoding: .utf8) { return text }
        let gb18030 = CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue))
        return String(data: data, encoding: .init(rawValue: gb18030)) ?? String(data: data, encoding: .utf16)
    }
}

/// 系统没有归进常用字段的专辑标签，各种格式的写法都不一样
nonisolated struct AlbumTags: Equatable, Sendable {
    var albumArtist = ""
    var composer = ""
    var genre = ""
    /// 没写时都是 0
    var year = 0
    var track = 0
    var disc = 0

    /// 碟号乘一千加曲目号，和 Kotlin 那边一致；没写曲目号时为 0
    var position: Int32 { track > 0 ? Int32(min(max(disc, 1), 99) * 1000 + min(track, 999)) : 0 }

    var isEmpty: Bool { self == AlbumTags() }

    static func read(from metadata: [AVMetadataItem]) async -> AlbumTags {
        var tags = AlbumTags()
        for item in metadata {
            switch name(of: item) {
            case "TRCK", "TRACKNUMBER", "TRKN", "TRACK": if tags.track == 0 { tags.track = await number(item) ?? 0 }
            case "TPOS", "DISCNUMBER", "DISK", "DISC": if tags.disc == 0 { tags.disc = await number(item) ?? 0 }
            case "TPE2", "ALBUMARTIST", "ALBUM ARTIST", "AART": if tags.albumArtist.isEmpty { tags.albumArtist = await text(item) }
            case "TCOM", "COMPOSER", "©WRT": if tags.composer.isEmpty { tags.composer = await text(item) }
            case "TCON", "GENRE", "©GEN": if tags.genre.isEmpty { tags.genre = await text(item) }
            // 原始发行年份不算：重制版和原版要分得开
            case "TDRC", "TYER", "DATE", "YEAR", "©DAY": if tags.year == 0 { tags.year = releaseYear(await text(item)) }
            default: break
            }
        }
        return tags
    }

    /// `2020`、`2020-03-01`、`01.03.2020` 里的年份
    static func releaseYear(_ text: String) -> Int {
        text.split { !$0.isASCII || !$0.isNumber }.lazy.compactMap { $0.count >= 4 ? Int($0.prefix(4)) : nil }.first { (1000...2999).contains($0) } ?? 0
    }

    private static func name(of item: AVMetadataItem) -> String {
        let raw = item.key as? String ?? item.identifier.map { $0.rawValue.components(separatedBy: "/").last ?? "" } ?? ""
        return (raw.removingPercentEncoding ?? raw).uppercased()
    }

    private static func text(_ item: AVMetadataItem) async -> String {
        ((try? await item.load(.stringValue)) ?? nil)?.trimmingCharacters(in: .whitespacesAndNewlines.union(.controlCharacters)) ?? ""
    }

    /// `3`、`3/12`，或者 M4A 里两字节一段的 `[0, 序号, 总数]`
    private static func number(_ item: AVMetadataItem) async -> Int? {
        if let text = try? await item.load(.stringValue), let value = Int(text.prefix { $0.isNumber }) { return value }
        guard let data = try? await item.load(.dataValue), data.count >= 4 else { return nil }
        return Int(data[data.startIndex + 2]) << 8 | Int(data[data.startIndex + 3])
    }
}
