import Foundation

/// 选择器让系统拷进临时目录的那一份
nonisolated enum PickedFile {
    /// 每次启动后第一次用到时清空一遍，这次启动以后选的都不会再被清掉
    private static let home = emptied(URL.temporaryDirectory.appending(path: "picked", directoryHint: .isDirectory))

    /// 清掉以前没来得及删的，比如导入到一半应用被关掉
    static func emptied(_ folder: URL) -> URL {
        try? FileManager.default.removeItem(at: folder)
        return folder
    }

    /// 系统总把同名的拷到同一个地方，后选的会换掉先选的。一次选的挪进一个单独的文件夹，还在排队没读到的就不受影响。
    /// 挪不动时照用原来那份
    static func claim(_ urls: [URL]) -> [URL] {
        let folder = home.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return urls.map { url in
            let own = folder.appending(path: url.lastPathComponent, directoryHint: url.hasDirectoryPath ? .isDirectory : .notDirectory)
            do { try FileManager.default.moveItem(at: url, to: own) } catch { return url }
            return own
        }
    }

    /// 只删临时目录里的那一份，文件夹连同里面的一起删，不会碰到用户自己的文件
    static func discard(_ url: URL) {
        let base = URL.temporaryDirectory.resolvingSymlinksInPath().path
        guard url.resolvingSymlinksInPath().path.hasPrefix(base.hasSuffix("/") ? base : base + "/") else { return }
        try? FileManager.default.removeItem(at: url)
    }

    /// 一次可能选了几百首，不能占着界面
    @concurrent
    static func discard(_ urls: [URL]) async { for url in urls { discard(url) } }
}
