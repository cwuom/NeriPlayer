import Foundation
import NeriCore

/// 把改过的歌名、歌手、封面和歌词写回这台设备上的文件：导入的歌和下载的歌都行，在线的歌没有文件可写
struct SongFileWriter {
    enum Lyrics { case embedded, sidecar }
    nonisolated enum Outcome { case whole, withoutCover, refused }

    nonisolated struct Target: Sendable {
        var url: URL
        var isDownload: Bool
    }

    let core: MusicCore
    let library: LocalLibrary
    let downloads: DownloadManager

    func target(of song: Song) async -> Target? {
        await downloads.file(of: song).map { Target(url: $0, isDownload: song.isRemote) }
    }

    /// 核对过的文件和它那时的样子。后面还要读标签、配歌词，真正换掉之前要再对一次
    nonisolated private struct Checked: Sendable {
        let url: URL
        private let size: Int64
        private let modified: Int64

        init(_ url: URL) {
            self.url = url
            (size, modified) = LocalScanner.stamp(of: url)
        }

        var isSame: Bool { LocalScanner.stamp(of: url) == (size, modified) }
    }

    /// 动手写之前再找一次。导入的歌还要核对内容，准备封面的工夫文件可能被换掉
    private func writableFile(of song: Song, since stamp: String?) async throws -> Checked? {
        if song.isRemote { return await target(of: song).map { Checked($0.url) } }
        return try await library.unchangedFile(for: song, since: stamp).map(Checked.init)
    }

    /// 打开编辑器时文件是什么样子。编辑的工夫同一个位置可能换成了另一首，保存时要对得上才写
    func stamp(of song: Song) async -> String? {
        try? await library.registeredFiles(for: [song])[song.key]?.stamp
    }

    /// 空的歌名和歌手表示不用动文件里的。`refused` 表示这种格式写不了，`stamp` 是打开编辑器时的
    func write(title: String?, artist: String?, cover: String?, of song: Song, since stamp: String? = nil) async throws -> Outcome {
        var picture: Data?
        if let cover { picture = await ImagePipeline.shared.data(cover, pixels: 1080) }
        guard let file = try await writableFile(of: song, since: stamp) else { return .refused }
        // 有的文件写着好几位歌手，读的时候只看得到第一位。没改的不写，免得把另外几位去掉
        let current = await LocalScanner.labels(at: file.url)
        var fields: [AudioTags.Field] = []
        if let title, title != current.title { fields.append(.init(name: "TITLE", value: title)) }
        if let artist, artist != current.artist { fields.append(.init(name: "ARTIST", value: artist)) }
        if !fields.isEmpty || picture != nil {
            guard try await write(fields, picture, song, file) else { return .refused }
        }
        return cover != nil && picture == nil ? .withoutCover : .whole
    }

    /// `opened` 是打开编辑器时读到的，用来分清哪些是用户自己删掉的
    func write(_ texts: LyricTexts, opened: LyricTexts?, as kind: Lyrics, of song: Song, since stamp: String? = nil) async throws -> Bool {
        guard let file = try await writableFile(of: song, since: stamp) else { return false }
        let tags = try await core.files.lyricTags(texts: texts, opened: opened, isMp4: ["m4a", "mp4"].contains(file.url.pathExtension.lowercased()))
        switch kind {
        case .embedded:
            return try await write(tags.map { .init(name: $0.name, value: $0.value) }, nil, song, file)
        case .sidecar:
            try await Self.save(tags.first?.value ?? "", beside: file)
            return true
        }
    }

    private func write(_ fields: [AudioTags.Field], _ picture: Data?, _ song: Song, _ file: Checked) async throws -> Bool {
        guard let bytes = try await Self.tag(file, fields, picture) else { return false }
        if song.isRemote {
            try await core.setDownloadSize(key: song.key, bytes: bytes)
        } else {
            try await library.scan()
        }
        return true
    }

    @concurrent
    nonisolated private static func tag(_ file: Checked, _ fields: [AudioTags.Field], _ cover: Data?) async throws -> Int64? {
        guard try AudioTags.write(fields, cover: cover, to: file.url, keepsRest: true, isSame: { file.isSame }) else { return nil }
        return LocalScanner.stamp(of: file.url).size
    }

    @concurrent
    nonisolated private static func save(_ text: String, beside file: Checked) async throws {
        guard file.isSame else { throw AudioTags.Problem.replaced }
        let url = file.url.deletingPathExtension().appendingPathExtension("lrc")
        if text.isEmpty {
            if FileManager.default.fileExists(atPath: url.path) { try FileManager.default.removeItem(at: url) }
        } else {
            try Data(text.utf8).write(to: url, options: .atomic)
        }
    }
}

extension SongFileWriter {
    init(_ app: AppModel) { self.init(core: app.core, library: app.local, downloads: app.downloads) }
}
