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

    /// 同名的两种格式会用同一个歌词文件，不是同一首就要分开
    @Test func aSongWithoutLyricsDoesNotBorrowThoseOfItsNamesake() async throws {
        let first = try album("a", ["Track.flac": "one", "Track.lrc": "words"])
        let second = try album("b", ["Track.mp3": "another"])
        _ = try await LocalScanner.copy(first, into: library)
        let folder = library.appending(path: "a", directoryHint: .isDirectory)
        #expect(try await LocalScanner.copy(second.appending(path: "Track.mp3"), into: folder) == ["Track 2.mp3"])
        #expect(read("a/Track 2.lrc") == nil)
        // 先有没歌词的，再来带歌词的
        #expect(try await LocalScanner.copy(second.appending(path: "Track.mp3"), into: library) == ["Track.mp3"])
        #expect(try await LocalScanner.copy(first.appending(path: "Track.flac"), into: library) == ["Track 2.flac"])
        #expect(read("Track.lrc") == nil)
        #expect(read("Track 2.lrc") == "words")
        // 只剩歌词、没有别的歌时，就是给它准备的
        let third = try album("c", ["Solo.mp3": "solo"])
        try Data("solo".utf8).write(to: library.appending(path: "Solo.lrc"))
        #expect(try await LocalScanner.copy(third.appending(path: "Solo.mp3"), into: library) == ["Solo.mp3"])
    }

    /// 几张碟拷过来都放在一个文件夹里。碟二的 Track 没有歌词，碟三同名的有，不能串
    @Test func discsWithTheSameTrackNameKeepTheirOwnLyrics() async throws {
        let folder = try album("专辑", [:])
        _ = try album("专辑/1", ["Intro.mp3": "intro", "Intro.lrc": "hello"])
        _ = try album("专辑/2", ["Track.mp3": "one"])
        _ = try album("专辑/3", ["Track.flac": "another", "Track.lrc": "words"])
        let placed = try await LocalScanner.copy(folder, into: library)
        #expect(placed.count == 3)
        let plain = try #require(placed.first { $0.contains("Track") && $0.hasSuffix(".mp3") })
        let sung = try #require(placed.first { $0.hasSuffix(".flac") })
        #expect(read(String(plain.dropLast(4)) + ".lrc") == nil)
        #expect(read(String(sung.dropLast(5)) + ".lrc") == "words")
        #expect(read("专辑/Intro.lrc") == "hello")
    }

    /// 一样大不等于一样
    @Test func anotherSongOfTheSameSizeIsStillImported() async throws {
        let first = try album("a", ["01.wav": "aaaa"]), second = try album("b", ["01.wav": "bbbb"])
        #expect(try await LocalScanner.copy(first.appending(path: "01.wav"), into: library) == ["01.wav"])
        #expect(try await LocalScanner.copy(second.appending(path: "01.wav"), into: library) == ["01 2.wav"])
        #expect(try await LocalScanner.copy(second.appending(path: "01.wav"), into: library) == ["01 2.wav"])
    }

    /// 读不了的文件夹、还没拷完的文件，都不能当成歌被删掉了
    @Test func songsOutOfSightAreNotForgotten() async throws {
        let folder = try album("library/专辑", ["a.mp3": "one"])
        try Data().write(to: library.appending(path: "b.mp3"))
        let known = ["专辑/a.mp3": "3:1", "b.mp3": "5:1", "gone.mp3": "1:1"], covers = scratch.folder.appending(path: "covers")
        #expect(await LocalScanner.scan(root: library, covers: covers, known: known).paths == ["专辑/a.mp3", "b.mp3"])
        let manager = FileManager.default
        try manager.setAttributes([.posixPermissions: 0], ofItemAtPath: folder.path)
        defer { try? manager.setAttributes([.posixPermissions: 0o755], ofItemAtPath: folder.path) }
        #expect(await LocalScanner.scan(root: library, covers: covers, known: known).paths == ["专辑/a.mp3", "b.mp3"], "别的文件夹读得到，里面删掉的要认")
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

    @MainActor private func makeCore(database: URL? = nil) -> MusicCore {
        let folder = scratch.folder
        return MusicCore(
            config: CoreConfig(
                databasePath: (database ?? folder.appending(path: "library.db")).path, documentsPath: library.path, downloadsPath: folder.path,
                syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)
            ),
            vault: KeychainVault()
        )
    }

    @MainActor private func file(_ path: String, size: Int64, modified: Int64 = 1) -> LocalFile {
        let song = Song(
            platform: .local, id: path, title: path, artist: "", album: "", durationMs: 60_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: path, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
        return LocalFile(song: song, relativePath: path, sizeBytes: size, modifiedAt: modified, albumArtist: "", year: 0)
    }

    /// 和真的扫描一样，大小和修改时间取自文件
    @MainActor private func scanned(_ path: String) -> LocalFile {
        let stamp = LocalScanner.stamp(of: library.appending(path: path))
        return file(path, size: stamp.size, modified: stamp.modified)
    }

    /// 系统能读的一小段无声音频，长度不同就是不同的歌
    private func sound(_ milliseconds: Int) -> Data {
        let bytes = 16 * milliseconds
        var wave = Data("RIFF".utf8)
        func append(_ value: Int, _ count: Int) {
            for index in 0..<count { wave.append(UInt8(truncatingIfNeeded: value >> (8 * index))) }
        }
        append(36 + bytes, 4)
        wave.append(contentsOf: "WAVEfmt ".utf8)
        for (value, count) in [(16, 4), (1, 2), (1, 2), (8000, 4), (16_000, 4), (2, 2), (16, 2)] { append(value, count) }
        wave.append(contentsOf: "data".utf8)
        append(bytes, 4)
        wave.append(Data(count: bytes))
        return wave
    }

    @MainActor private func writer(for core: MusicCore) -> SongFileWriter {
        let local = LocalLibrary(core: core, root: library)
        let downloads = DownloadManager(
            core: core, settings: AppSettings(), cache: StreamCache(directory: scratch.folder, limitBytes: 0),
            local: local, transfer: DownloadTests.Transfers()
        )
        return SongFileWriter(core: core, library: local, downloads: downloads)
    }

    @MainActor
    @Test func readingAndEditingAnOldQueueFollowTheRegistration() async throws {
        let core = makeCore()
        let writer = writer(for: core), local = writer.library, downloads = writer.downloads
        let original = file("A.mp3", size: 1), queued = original.song
        try await core.syncLocalFiles(changed: [original], existingPaths: ["A.mp3"], unreadSizes: [])
        _ = try album("library", ["A.mp3": "A", "A.lrc": "A"])
        let before = await writer.target(of: queued)
        #expect(before?.url == library.appending(path: "A.mp3"))
        _ = try album("library", ["A.mp3": "BB", "A.lrc": "B", "moved.mp3": "A", "moved.lrc": "A"])
        try await core.syncLocalFiles(changed: [scanned("moved.mp3"), scanned("A.mp3")], existingPaths: ["A.mp3", "moved.mp3"], unreadSizes: [])
        let moved = library.appending(path: "moved.mp3")
        #expect(await downloads.file(of: queued) == moved)
        let targets = await downloads.files(of: [queued, file("missing.mp3", size: 1).song])
        #expect(targets[queued.key]?.url == moved)
        #expect(targets.count == 1)
        #expect(await local.lyrics(for: queued)?.lyric == "A")
        let texts = LyricTexts(lyric: "edited", translation: "", romanization: "")
        #expect(try await writer.write(texts, opened: nil, as: .sidecar, of: queued))
        #expect(read("moved.lrc") == "edited" && read("A.lrc") == "B")

        _ = try await core.hideLocalSongs(keys: [queued.key])
        #expect(await downloads.file(of: queued) == nil)
        #expect(await downloads.files(of: [queued]).isEmpty)
        #expect(await local.lyrics(for: queued)?.lyric == "edited")
        #expect(try await writer.write(texts, opened: nil, as: .sidecar, of: queued) == false)
        #expect(try await writer.write(title: "new", artist: "", cover: nil, of: queued) == .refused)
        #expect(read("A.lrc") == "B" && read("A.mp3") == "BB")
    }

    @MainActor
    @Test func songsHiddenFromTheLibraryKeepTheirLyrics() async throws {
        let core = makeCore()
        let local = LocalLibrary(core: core, root: library)
        _ = try album("library", ["A.mp3": "A", "A.lrc": "words"])
        let stamp = LocalScanner.stamp(of: library.appending(path: "A.mp3"))
        let original = file("A.mp3", size: stamp.size, modified: stamp.modified)
        try await core.syncLocalFiles(changed: [original], existingPaths: ["A.mp3"], unreadSizes: [])
        _ = try await core.hideLocalSongs(keys: [original.song.key])
        #expect(await local.lyrics(for: original.song)?.lyric == "words")

        _ = try album("library", ["A.mp3": "another song", "A.lrc": "other words"])
        #expect(await local.lyrics(for: original.song) == nil)
    }

    @MainActor
    @Test func tagWritesRecheckTheFileAfterReview() async throws {
        let core = makeCore()
        let writer = writer(for: core)
        let runner = CurationRunner(core: core, local: writer.library) { _, _ in }
        let frame = Data([0xff, 0xfb, 0x90, 0x64]) + Data(count: 413)
        let original = file("A.mp3", size: Int64(frame.count))
        let first = try album("library", [:]).appending(path: "A.mp3")
        try frame.write(to: first)
        try await core.syncLocalFiles(changed: [original], existingPaths: ["A.mp3"], unreadSizes: [])
        runner.use(await writer.downloads.files(of: [original.song]))
        let moved = library.appending(path: "moved.mp3")
        try FileManager.default.moveItem(at: first, to: moved)
        let other = frame + frame
        try other.write(to: first)
        try await core.syncLocalFiles(
            changed: [scanned("moved.mp3"), scanned("A.mp3")],
            existingPaths: ["A.mp3", "moved.mp3"], unreadSizes: []
        )
        let applied: Bool = await withCheckedContinuation { continuation in
            runner.write(song: original.song, tags: [FileTag(name: "LYRICS", value: "batch")], cover: nil) { @Sendable result in
                continuation.resume(returning: result.boolValue)
            }
        }
        #expect(applied)
        #expect(try Data(contentsOf: moved).range(of: Data("batch".utf8)) != nil)
        // 分析的是这一份，写之前已经换成了另一份，挑好的就不能写进去
        runner.use(await writer.downloads.files(of: [original.song]))
        let seen: Bool = await withCheckedContinuation { continuation in runner.inspect(song: original.song) { @Sendable in continuation.resume(returning: $0 != nil) } }
        #expect(seen)
        try (other + frame).write(to: moved)
        try await core.syncLocalFiles(changed: [scanned("moved.mp3")], existingPaths: ["A.mp3", "moved.mp3"], unreadSizes: [])
        let late: Bool = await withCheckedContinuation { continuation in
            runner.write(song: original.song, tags: [FileTag(name: "LYRICS", value: "late")], cover: nil) { @Sendable in continuation.resume(returning: $0.boolValue) }
        }
        #expect(!late)
        #expect(try Data(contentsOf: moved) == other + frame)
        // 批量写完会扫描一次
        try await core.syncLocalFiles(changed: [scanned("moved.mp3")], existingPaths: ["A.mp3", "moved.mp3"], unreadSizes: [])
        #expect(try await writer.write(title: "renamed", artist: "", cover: nil, of: original.song) == .whole)
        // 只差封面的那次不带歌名和歌手，文件里后来改成什么就是什么
        #expect(try await writer.write(title: nil, artist: nil, cover: nil, of: original.song) == .whole)
        #expect(await LocalScanner.labels(at: moved).title == "renamed")
        #expect(try Data(contentsOf: moved).range(of: Data("renamed".utf8)) != nil)
        #expect(try Data(contentsOf: first) == other)
    }

    /// 标签写进去了、后一步没成，再试一次不能当成文件被人换过
    @MainActor
    @Test func aTagWriteCanBeTriedAgain() async throws {
        let core = makeCore(database: scratch.folder)
        let runner = CurationRunner(core: core, local: LocalLibrary(core: core, root: library)) { _, _ in }
        let song = file("A.mp3", size: 1).song, url = try album("library", [:]).appending(path: "A.mp3")
        try (Data([0xff, 0xfb, 0x90, 0x64]) + Data(count: 413)).write(to: url)
        runner.use([song.key: .init(url: url, isDownload: true)])
        let seen: Bool = await withCheckedContinuation { continuation in runner.inspect(song: song) { @Sendable in continuation.resume(returning: $0 != nil) } }
        #expect(seen)
        for words in ["first try", "second one"] {
            // 数据库打不开，大小记不进去
            let isDone: Bool = await withCheckedContinuation { continuation in
                runner.write(song: song, tags: [FileTag(name: "LYRICS", value: words)], cover: nil) { @Sendable in continuation.resume(returning: $0.boolValue) }
            }
            #expect(!isDone)
            #expect(try Data(contentsOf: url).range(of: Data(words.utf8)) != nil)
        }
    }

    /// 文件夹里有一部分读不了，读得到的也要出现在曲库里，还要让人知道缺了
    @MainActor
    @Test func whatCouldBeCopiedShowsUpEvenIfTheRestCouldNot() async throws {
        let core = makeCore(), local = LocalLibrary(core: core, root: library)
        let folder = try album("专辑", [:]), closed = try album("专辑/锁着", ["c.wav": "c"]), other = try album("另一张", [:])
        try sound(1100).write(to: folder.appending(path: "a.wav"))
        try sound(1200).write(to: other.appending(path: "b.wav"))
        let manager = FileManager.default
        try manager.setAttributes([.posixPermissions: 0], ofItemAtPath: closed.path)
        defer { try? manager.setAttributes([.posixPermissions: 0o755], ofItemAtPath: closed.path) }
        let broken = folder.appending(path: "0.wav")
        try sound(1300).write(to: broken)
        try manager.setAttributes([.posixPermissions: 0], ofItemAtPath: broken.path)
        await #expect(throws: CocoaError.self) { try await local.importFiles([folder, other]) }
        #expect(Set(try await core.localSongs().map(\.title)) == ["a", "b"])
    }

    /// 选择器拷到临时目录的那一份进了曲库就删，别处打开的文件要留着
    @MainActor
    @Test func pickedCopiesAreGoneOnceTheyAreInTheLibrary() async throws {
        let core = makeCore(), local = LocalLibrary(core: core, root: library)
        let disc = try album("Disc 1", ["a.lrc": "words"]), inner = try album("Disc 1/附赠", [:]), single = scratch.folder.appending(path: "b.wav")
        try sound(1100).write(to: disc.appending(path: "a.wav"))
        try sound(1200).write(to: inner.appending(path: "c.wav"))
        try sound(1300).write(to: single)
        #expect(try await local.importFiles([disc, single], arePicked: true).added == 3)
        let manager = FileManager.default
        #expect(!manager.fileExists(atPath: disc.path) && !manager.fileExists(atPath: single.path))
        #expect(Set(try await core.localSongs().map(\.title)) == ["a", "b", "c"])
        #expect(read("Music/Disc 1/a.lrc") == "words")
        // 没拷成的也不留
        let locked = try album("锁着", ["d.wav": "d"])
        try manager.setAttributes([.posixPermissions: 0], ofItemAtPath: locked.appending(path: "d.wav").path)
        await #expect(throws: CocoaError.self) { try await local.importFiles([locked], arePicked: true) }
        #expect(!manager.fileExists(atPath: locked.path))
        // 歌词和歌一起选，要跟着同名的那首走
        let loose = try album("散的", ["f.lrc": "sung", "g.lrc": "nobody", "h.LRC": "loud"])
        for (index, name) in ["f.wav", "h.wav"].enumerated() { try sound(1500 + index).write(to: loose.appending(path: name)) }
        // 名字像歌词的文件夹不是歌词
        let odd = try album("唱片.lrc", [:])
        try sound(1700).write(to: odd.appending(path: "i.wav"))
        let picked = PickedFile.claim(["f.lrc", "g.lrc", "h.LRC", "f.wav", "h.wav"].map { loose.appending(path: $0) } + [odd])
        #expect(try await local.importFiles(picked, arePicked: true).added == 3)
        #expect(read("Music/f.lrc") == "sung" && read("Music/g.lrc") == nil && read("Music/h.lrc") == "loud")
        #expect(manager.fileExists(atPath: library.appending(path: "Music/唱片.lrc/i.wav").path))
        #expect(picked.allSatisfy { !manager.fileExists(atPath: $0.path) })
        let opened = try album("别处", [:]).appending(path: "e.wav")
        try sound(1400).write(to: opened)
        #expect(try await local.importFiles([opened]).added == 1)
        #expect(manager.fileExists(atPath: opened.path))
    }

    @MainActor
    @Test func deletionStopsOnScanOrLookupFailure() async throws {
        let original = file("A.mp3", size: 1)
        let core = makeCore()
        try await core.syncLocalFiles(changed: [original], existingPaths: ["A.mp3"], unreadSizes: [])
        _ = try album("library", ["A.mp3": "B", "A.lrc": "B"])
        let local = LocalLibrary(core: core, root: library)
        let failed = Task<Int, any Error> { throw CocoaError(.fileReadUnknown) }
        await #expect(throws: CocoaError.self) { try await local.deleteFiles([original.song], seen: seen([original]), after: failed) }
        #expect(read("A.mp3") == "B" && read("A.lrc") == "B")
        let broken = LocalLibrary(core: makeCore(database: scratch.folder), root: library)
        await #expect(throws: (any Error).self) { try await broken.deleteFiles([original.song], seen: seen([original]), after: nil) }
        #expect(read("A.mp3") == "B" && read("A.lrc") == "B")
    }

    @MainActor
    @Test func deletingFromAnOldQueueUsesOnlyRegisteredPaths() async throws {
        let core = makeCore()
        let original = file("A.mp3", size: 1)
        try await core.syncLocalFiles(changed: [original], existingPaths: ["A.mp3"], unreadSizes: [])
        _ = try album("library", ["A.mp3": "BB", "A.lrc": "B", "hidden.mp3": "C", "hidden.lrc": "C"])
        _ = try album("library/sub", ["A.mp3": "A", "A.lrc": "A"])
        let hidden = scanned("hidden.mp3")
        try await core.syncLocalFiles(
            changed: [scanned("sub/A.mp3"), scanned("A.mp3"), hidden],
            existingPaths: ["A.mp3", "sub/A.mp3", "hidden.mp3"], unreadSizes: []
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
        // 列出来的时候它还在原来的位置
        let listed = ["A.mp3": try #require(try await core.localFileStamps()["sub/A.mp3"])]
        try await LocalLibrary(core: core, root: library).deleteFiles([hidden.song, original.song], seen: listed, after: nil)
        #expect(read("sub/A.mp3") == nil && read("sub/A.lrc") == nil)
        #expect(read("A.mp3") == "BB" && read("A.lrc") == "B")
        #expect(read("hidden.mp3") == "C" && read("hidden.lrc") == "C")
    }

    private func seen(_ files: [LocalFile]) -> [String: String] {
        Dictionary(uniqueKeysWithValues: files.map { ($0.relativePath, "\($0.sizeBytes):\($0.modifiedAt)") })
    }

    /// 歌挪了位置，新的那份一时读不出来。记录要等读出来再对，不能先当成删掉了
    @MainActor
    @Test func aMovedFileThatCannotBeReadYetIsNotForgotten() async throws {
        let core = makeCore(), manager = FileManager.default
        let local = LocalLibrary(core: core, root: library)
        let first = try album("library", [:]).appending(path: "A.wav")
        try sound(500).write(to: first)
        try await local.scan()
        let song = try #require(try await core.localSongs().first)
        try await core.setFavorite(song: song, favorite: true)
        let moved = try album("library/sub", [:]).appending(path: "A.wav")
        try manager.moveItem(at: first, to: moved)
        try manager.setAttributes([.posixPermissions: 0], ofItemAtPath: moved.path)
        try await local.scan()
        #expect(try await core.localFavoriteKeys() == [song.key])
        try manager.setAttributes([.posixPermissions: 0o644], ofItemAtPath: moved.path)
        try await local.scan()
        #expect(try await core.localFavoriteKeys() == [song.key])
        #expect(try await core.localSongs().map(\.key) == [song.key])
        try manager.removeItem(at: moved)
        try await local.scan()
        #expect(try await core.localFavoriteKeys().isEmpty)
    }

    /// 平台上没有歌词，或者断着网根本问不到，都用下载时写进文件的那份
    @MainActor
    @Test func downloadedSongsShowTheirOwnLyricsOffline() async throws {
        let core = makeCore(), local = LocalLibrary(core: core, root: library)
        let folder = try album("downloads", ["1.mp3": "A", "1.lrc": "[00:01.00]文件里的词"])
        let song = Song(
            platform: .netease, id: "1", title: "A", artist: "", album: "", durationMs: 60_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
        func words(online: String?) async throws -> String {
            try await local.withLyrics(of: song) { $0.isEmpty } load: { kept in
                if let kept { return kept.lyric }
                guard let online else { throw URLError(.notConnectedToInternet) }
                return online
            }
        }
        await #expect(throws: URLError.self, "没有下载过的照样报错") { try await words(online: nil) }
        #expect(try await words(online: "") == "")
        local.downloaded = { _ in folder.appending(path: "1.mp3") }
        #expect(try await words(online: "平台的词") == "平台的词")
        #expect(try await words(online: "") == "[00:01.00]文件里的词")
        #expect(try await words(online: nil) == "[00:01.00]文件里的词")
        #expect(await local.downloadedLyrics(for: song)?.source == .netease, "以前下载的没有写是哪家的")

        let tagged = folder.appending(path: "2.mp3"), frame = Data([0xff, 0xfb, 0x90, 0x64]) + Data(count: 413)
        try (0..<200).reduce(into: Data()) { data, _ in data += frame }.write(to: tagged)
        let tags = try await core.files.lyricTags(texts: LyricTexts(lyric: "[00:01.00]词", translation: "", romanization: "", source: .qq), opened: nil, isMp4: false)
        #expect(try AudioTags.write(tags.map { .init(name: $0.name, value: $0.value) }, cover: nil, to: tagged))
        local.downloaded = { _ in tagged }
        #expect(await local.downloadedLyrics(for: song)?.source == .qq)
    }

    /// 扫描之后、动手之前，同一个位置换成了别的歌
    @MainActor
    @Test func filesReplacedAfterTheScanAreNeitherDeletedNorRewritten() async throws {
        let core = makeCore()
        let writer = writer(for: core), local = writer.library
        _ = try album("library", ["A.mp3": "A", "A.lrc": "A", "B.mp3": "B", "B.lrc": "B", "C.mp3": "C", "C.lrc": "C"])
        let names = ["A.mp3", "B.mp3", "C.mp3"], files = names.map { scanned($0) }
        try await core.syncLocalFiles(changed: files, existingPaths: Set(names), unreadSizes: [])
        let replaced = files[0].song
        let runner = CurationRunner(core: core, local: local) { _, _ in }
        runner.use(await writer.downloads.files(of: [replaced]))
        _ = try album("library", ["A.mp3": "another song", "A.lrc": "other words"])
        try FileManager.default.removeItem(at: library.appending(path: "C.mp3"))

        let texts = LyricTexts(lyric: "edited", translation: "", romanization: "")
        await #expect(throws: CocoaError.self) { try await writer.write(texts, opened: nil, as: .sidecar, of: replaced) }
        await #expect(throws: CocoaError.self) { try await writer.write(title: "A", artist: "", cover: nil, of: replaced) }
        let applied: Bool = await withCheckedContinuation { continuation in
            runner.write(song: replaced, tags: [FileTag(name: "LYRICS", value: "batch")], cover: nil) { @Sendable result in
                continuation.resume(returning: result.boolValue)
            }
        }
        #expect(!applied)
        try await core.syncLocalFiles(changed: [files[2]], existingPaths: Set(names), unreadSizes: [])
        let before = try await core.localFileStamps()
        await #expect(throws: CocoaError.self) { try await local.delete(files.map(\.song), seen: before) }
        #expect(read("A.mp3") == "another song" && read("A.lrc") == "other words")
        #expect(read("B.mp3") == nil && read("B.lrc") == nil, "没变过的照样删")
        #expect(read("C.lrc") == nil, "文件已经不在的，旁边的歌词要清理")
        #expect(try await core.localSongs().map(\.key) == [replaced.key])

        // 问要不要删、改到一半的时候扫描跟上了，编号没变，里面已经是另一首
        try await core.syncLocalFiles(changed: [scanned("A.mp3")], existingPaths: ["A.mp3"], unreadSizes: [])
        let listed = try await core.localFileStamps()
        #expect(try await !local.deleteFiles([replaced], seen: before, after: nil))
        let opened = try #require(before["A.mp3"])
        await #expect(throws: CocoaError.self) { try await writer.write(texts, opened: nil, as: .sidecar, of: replaced, since: opened) }
        await #expect(throws: CocoaError.self) { try await writer.write(title: "A", artist: "", cover: nil, of: replaced, since: opened) }
        #expect(read("A.mp3") == "another song" && read("A.lrc") == "other words")
        #expect(await writer.stamp(of: replaced) == listed["A.mp3"])

        // 看到现在这首以后还想删，就是删它
        try await local.delete([replaced], seen: listed)
        #expect(read("A.mp3") == nil && read("A.lrc") == nil)
    }

    /// 文件只是挪了位置，还没有扫描过
    @MainActor
    @Test func editsFollowAFileThatMovedSinceTheScan() async throws {
        let core = makeCore()
        let writer = writer(for: core)
        let first = try album("library", [:]).appending(path: "A.wav")
        try sound(500).write(to: first)
        try await writer.library.scan()
        let song = try #require(try await core.localSongs().first)
        let folder = try album("library/sub", [:])
        try FileManager.default.moveItem(at: first, to: folder.appending(path: "A.wav"))
        try sound(900).write(to: first)
        let texts = LyricTexts(lyric: "edited", translation: "", romanization: "")
        let opened = await writer.stamp(of: song)
        #expect(try await writer.write(texts, opened: nil, as: .sidecar, of: song, since: opened))
        #expect(read("sub/A.lrc") == "edited" && read("A.lrc") == nil)
    }

    @MainActor
    @Test func aHiddenSongNeverPlaysAnotherFile() async throws {
        let core = makeCore()
        _ = try album("library", ["A.mp3": "A"])
        let hidden = scanned("A.mp3")
        try await core.syncLocalFiles(changed: [hidden], existingPaths: ["A.mp3"], unreadSizes: [])
        _ = try await core.hideLocalSongs(keys: [hidden.song.key])
        let engine = SilentEngine()
        core.player.attach(engine: engine)
        core.player.play(songs: [hidden.song], startIndex: 0, shuffle: false, playlistId: 0, source: nil, positionMs: 0)
        for _ in 0..<100 where engine.item == nil { try await Task.sleep(for: .milliseconds(10)) }
        #expect(engine.item?.stream.url.hasSuffix("/A.mp3") == true)

        engine.item = nil
        _ = try album("library", ["A.mp3": "another song"])
        nonisolated(unsafe) var problem: ErrorKind?
        let watching = core.player.observe { problem = $0.error }
        core.player.play(songs: [hidden.song], startIndex: 0, shuffle: false, playlistId: 0, source: nil, positionMs: 0)
        for _ in 0..<200 where problem == nil { try await Task.sleep(for: .milliseconds(10)) }
        watching.cancel()
        #expect(problem == .unavailable && engine.item == nil)
    }

    /// 同名的三种格式一起删，最后一份走了歌词才走；换过内容的那首不删，它的歌词也留着
    @Test func deletingManySongsTakesTheirLyricsAlong() async throws {
        _ = try album("library/a", ["Track.mp3": "1", "Track.flac": "2", "Track.wav": "3", "Track.lrc": "old", "New.mp3": "4", "New.lrc": "new", "Left.mp3": "5", "Left.lrc": "left"])
        let files = ["Track.mp3", "Track.flac", "Track.wav", "New.mp3"].map { "a/\($0)" }.map { path in
            let stamp = LocalScanner.stamp(of: library.appending(path: path))
            return (path: path, stamp: "\(path.hasSuffix("New.mp3") ? stamp.size + 1 : stamp.size):\(stamp.modified)")
        }
        #expect(try await LocalScanner.remove(Array(files.prefix(2)), under: library))
        #expect(read("a/Track.lrc") == "old")
        #expect(try await !LocalScanner.remove(files, under: library))
        #expect(Set(try FileManager.default.contentsOfDirectory(atPath: library.appending(path: "a").path)) == ["New.mp3", "New.lrc", "Left.mp3", "Left.lrc"])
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
