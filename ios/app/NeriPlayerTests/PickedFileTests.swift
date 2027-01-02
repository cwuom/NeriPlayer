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
