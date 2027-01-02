import Foundation
import Testing
@testable import NeriPlayer

/// 选文件时系统拷进来的那一份读完要删，用户自己的文件一个都不能动
struct PickedFileTests {
    @Test func theCopyIsRemoved() throws {
        let inbox = URL.temporaryDirectory.appending(path: "inbox-\(UUID().uuidString)", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: inbox, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: inbox) }
        let copy = inbox.appending(path: "音源 (1).js")
        try Data("/* */".utf8).write(to: copy)
        PickedFile.discard(copy)
        #expect(!FileManager.default.fileExists(atPath: copy.path))
    }

    /// 导入音乐时选的是整个文件夹
    @Test func aFolderIsRemovedWithEverythingInIt() throws {
        let scratch = Scratch(), folder = scratch.folder.appending(path: "Disc 1", directoryHint: .isDirectory)
        let inner = folder.appending(path: "附赠", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: inner, withIntermediateDirectories: true)
        try Data("a".utf8).write(to: inner.appending(path: "a.mp3"))
        PickedFile.discard(folder)
        #expect(!FileManager.default.fileExists(atPath: folder.path))
        #expect(FileManager.default.fileExists(atPath: scratch.folder.path))
    }

    /// 前一批还在排队，又选了同名的文件夹：系统会拷到同一个地方，两批不能互相换掉、删掉
    @Test func picksOfTheSameNameStayApart() throws {
        let scratch = Scratch(), manager = FileManager.default, place = scratch.folder.appending(path: "Disc 1", directoryHint: .isDirectory)
        func pick(_ words: String) throws -> [URL] {
            try manager.createDirectory(at: place, withIntermediateDirectories: true)
            try Data(words.utf8).write(to: place.appending(path: "a.mp3"))
            let single = scratch.folder.appending(path: "b.mp3")
            try Data(words.utf8).write(to: single)
            return PickedFile.claim([place, single])
        }
        let first = try pick("first"), second = try pick("second")
        #expect(first.map(\.lastPathComponent) == ["Disc 1", "b.mp3"] && !manager.fileExists(atPath: place.path))
        second.forEach(PickedFile.discard)
        #expect(try String(contentsOf: first[0].appending(path: "a.mp3"), encoding: .utf8) == "first")
        // 一起选的还有没读完的，不能提前删
        PickedFile.discard(first[0])
        #expect(try String(contentsOf: first[1], encoding: .utf8) == "first")
        PickedFile.discard(first[1])
        #expect((first + second).allSatisfy { !manager.fileExists(atPath: $0.path) })
    }

    /// 上次没删完的清掉，旁边的文件和这次选的都要留着
    @Test func onlyLeftoversOfEarlierRunsAreCleared() throws {
        let scratch = Scratch(), manager = FileManager.default, picked = scratch.folder.appending(path: "picked", directoryHint: .isDirectory)
        let old = picked.appending(path: "old/Disc 1", directoryHint: .isDirectory), neighbor = scratch.folder.appending(path: "picked.mp3")
        try manager.createDirectory(at: old, withIntermediateDirectories: true)
        for file in [old.appending(path: "a.mp3"), neighbor] { try Data("a".utf8).write(to: file) }
        #expect(PickedFile.emptied(picked) == picked && !manager.fileExists(atPath: picked.path))
        #expect(try String(contentsOf: neighbor, encoding: .utf8) == "a")
        let mine = PickedFile.claim([neighbor]), later = PickedFile.claim([])
        defer { mine.forEach(PickedFile.discard) }
        #expect(later.isEmpty)
        #expect(try String(contentsOf: mine[0], encoding: .utf8) == "a")
    }

    @Test func filesOutsideStay() throws {
        let own = URL.documentsDirectory.appending(path: "keep-\(UUID().uuidString).js")
        try Data("/* */".utf8).write(to: own)
        defer { try? FileManager.default.removeItem(at: own) }
        PickedFile.discard(own)
        #expect(FileManager.default.fileExists(atPath: own.path))
        // 绕一圈又回到外面的路径也不行
        PickedFile.discard(URL.temporaryDirectory.appending(path: "../Documents/\(own.lastPathComponent)"))
        #expect(FileManager.default.fileExists(atPath: own.path))
    }
}
