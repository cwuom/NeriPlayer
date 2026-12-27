import Foundation
import NeriCore
import Testing
@testable import NeriPlayer

/// 歌词靠文件名认歌，导入时改了名也不能认错
struct ImportTests {
    private let scratch = Scratch()
    private var library: URL { scratch.folder.appending(path: "library", directoryHint: .isDirectory) }

    private func album(_ name: String, _ files: [String: String]) throws -> URL {
        let folder = scratch.folder.appending(path: name, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        for (file, content) in files { try Data(content.utf8).write(to: folder.appending(path: file)) }
        return folder
    }

    private func read(_ name: String) -> String? {
        (try? Data(contentsOf: library.appending(path: name))).map { String(decoding: $0, as: UTF8.self) }
    }

    @Test func lyricsFollowTheRenamedSong() async throws {
        let first = try album("a", ["Track.mp3": "one"])
        let second = try album("b", ["Track.mp3": "another", "Track.lrc": "words"])
        #expect(try await LocalScanner.copy(first.appending(path: "Track.mp3"), into: library) == ["Track.mp3"])
        #expect(try await LocalScanner.copy(second.appending(path: "Track.mp3"), into: library) == ["Track 2.mp3"])
        #expect(read("Track 2.lrc") == "words")
        #expect(read("Track.lrc") == nil, "原来那首没有歌词，不能多出别人的")
    }

    @Test func lyricsOfAnotherSongAreNotTaken() async throws {
        let first = try album("a", ["Track.flac": "one", "Track.lrc": "old"])
        let second = try album("b", ["Track.mp3": "another", "Track.lrc": "new"])
        _ = try await LocalScanner.copy(first.appending(path: "Track.flac"), into: library)
        #expect(try await LocalScanner.copy(second.appending(path: "Track.mp3"), into: library) == ["Track 2.mp3"])
        #expect(read("Track.lrc") == "old")
        #expect(read("Track 2.lrc") == "new")
    }

    @Test func importingAgainOnlyAddsMissingLyrics() async throws {
        let album = try album("专辑", ["Track.mp3": "one"])
        #expect(try await LocalScanner.copy(album, into: library) == ["专辑/Track.mp3"])
        try Data("words".utf8).write(to: album.appending(path: "Track.lrc"))
        #expect(try await LocalScanner.copy(album, into: library) == ["专辑/Track.mp3"])
        #expect(read("专辑/Track.lrc") == "words")
        try Data("changed".utf8).write(to: album.appending(path: "Track.lrc"))
        #expect(try await LocalScanner.copy(album, into: library) == ["专辑/Track.mp3"])
        #expect(read("专辑/Track.lrc") == "words", "已经有的歌词不覆盖")
    }

    private final class SilentEngine: AudioEngine {
        var item: EngineItem?
        func prepareForLoad() {}
        func load(item: EngineItem, startMs: Int64, autoplay: Bool) { self.item = item }
        func enqueueNext(item: EngineItem?) {}
        func skipToEnqueued() {}
        func play() {}
        func pause() {}
        func stop() {}
        func seek(positionMs: Int64) {}
        func setRate(rate: Float) {}
        func positionMs() -> Int64 { 0 }
    }

    @MainActor
    @Test func deletingFromAnOldQueueUsesOnlyRegisteredPaths() async throws {
        let folder = scratch.folder
        let core = MusicCore(
            config: CoreConfig(
                databasePath: folder.appending(path: "library.db").path, documentsPath: library.path, downloadsPath: folder.path,
                syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)
            ),
            vault: KeychainVault()
        )
        func file(_ path: String, size: Int64) -> LocalFile {
            let song = Song(
                platform: .local, id: path, title: path, artist: "", album: "", durationMs: 60_000, coverUrl: nil, artists: [], albumId: nil,
                partId: 0, relativePath: path, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
            )
            return LocalFile(song: song, relativePath: path, sizeBytes: size, modifiedAt: 1, albumArtist: "", year: 0)
        }
        let original = file("A.mp3", size: 1)
        try await core.syncLocalFiles(changed: [original], existingPaths: ["A.mp3"])
        _ = try album("library", ["A.mp3": "BB", "A.lrc": "B", "hidden.mp3": "C", "hidden.lrc": "C"])
        _ = try album("library/sub", ["A.mp3": "A", "A.lrc": "A"])
        let hidden = file("hidden.mp3", size: 1)
        try await core.syncLocalFiles(
            changed: [file("sub/A.mp3", size: 1), file("A.mp3", size: 2), hidden],
            existingPaths: ["A.mp3", "sub/A.mp3", "hidden.mp3"]
        )
        _ = try await core.hideLocalSongs(keys: [hidden.song.key])
        let engine = SilentEngine()
        core.player.attach(engine: engine)
        core.player.play(songs: [original.song], startIndex: 0, shuffle: false, playlistId: 0, source: nil, positionMs: 0)
        for _ in 0..<100 where engine.item == nil { try await Task.sleep(for: .milliseconds(10)) }
        let item = try #require(engine.item)
        #expect(item.stream.url.hasSuffix("/sub/A.mp3"))
        core.player.onPlaybackChanged(token: item.token, playing: true, buffering: false)
        for second in 1...11 {
            core.player.onProgress(token: item.token, positionMs: Int64(second * 1000), durationMs: 60_000)
        }
        var played: PlayedSong?
        for _ in 0..<100 where played == nil { played = try await core.recentlyPlayed(limit: 1).first }
        #expect(played?.song.relativePath == "sub/A.mp3")
        try await LocalLibrary(core: core).deleteFiles([hidden.song, original.song], in: library)
        #expect(read("sub/A.mp3") == nil && read("sub/A.lrc") == nil)
        #expect(read("A.mp3") == "BB" && read("A.lrc") == "B")
        #expect(read("hidden.mp3") == "C" && read("hidden.lrc") == "C")
    }

    @Test func lyricsGoAwayWithTheirSong() async throws {
        let first = try album("a", ["Track.mp3": "one", "Track.lrc": "old", "Track.flac": "lossless", "Track 2.mp3": "two", "Track 2.lrc": "second"])
        _ = try await LocalScanner.copy(first, into: library)
        try LocalScanner.remove(library.appending(path: "a/Track.mp3"))
        #expect(read("a/Track.lrc") == "old", "另一首同名的还要用")
        try LocalScanner.remove(library.appending(path: "a/Track.flac"))
        #expect(read("a/Track.lrc") == nil)
        #expect(read("a/Track 2.lrc") == "second")
        // 换一首同名、没带歌词的，不能拿到上一首的
        let second = try album("b", ["Track.mp3": "another"])
        _ = try await LocalScanner.copy(second.appending(path: "Track.mp3"), into: library.appending(path: "a", directoryHint: .isDirectory))
        #expect(read("a/Track.mp3") == "another" && read("a/Track.lrc") == nil)
        #expect(throws: Never.self) { try LocalScanner.remove(library.appending(path: "a/gone.mp3")) }
    }
}
