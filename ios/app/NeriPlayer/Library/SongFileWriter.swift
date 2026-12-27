import Foundation
import NeriCore

/// 把改过的歌名、歌手、封面和歌词写回这台设备上的文件：导入的歌和下载的歌都行，在线的歌没有文件可写
struct SongFileWriter {
    enum Lyrics { case embedded, sidecar }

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

    /// 返回 false 表示这种格式写不了
    func write(title: String, artist: String, cover: String?, of song: Song) async throws -> Bool {
        var picture: Data?
        if let cover { picture = await ImagePipeline.shared.data(cover, pixels: 1080) }
        guard let target = await target(of: song) else { return false }
        return try await write([.init(name: "TITLE", value: title), .init(name: "ARTIST", value: artist)], picture, song, target)
    }

    func write(_ texts: LyricTexts, as kind: Lyrics, of song: Song) async throws -> Bool {
        guard let target = await target(of: song) else { return false }
        let tags = core.files.lyricTags(texts: texts)
        switch kind {
        case .embedded:
            return try await write(tags.map { .init(name: $0.name, value: $0.value) }, nil, song, target)
        case .sidecar:
            let file = target.url.deletingPathExtension().appendingPathExtension("lrc")
            try await Self.save(tags.first?.value ?? "", to: file)
            return true
        }
    }

    private func write(_ fields: [AudioTags.Field], _ picture: Data?, _ song: Song, _ target: Target) async throws -> Bool {
        guard let bytes = try await Self.tag(target.url, fields, picture) else { return false }
        if target.isDownload {
            try await core.setDownloadSize(key: song.key, bytes: bytes)
        } else {
            try await library.scan()
        }
        return true
    }

    @concurrent
    nonisolated private static func tag(_ url: URL, _ fields: [AudioTags.Field], _ cover: Data?) async throws -> Int64? {
        guard try AudioTags.write(fields, cover: cover, to: url, keepsRest: true) else { return nil }
        return Int64(try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0)
    }

    @concurrent
    nonisolated private static func save(_ text: String, to url: URL) async throws {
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
