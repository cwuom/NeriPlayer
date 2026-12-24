import Foundation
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
