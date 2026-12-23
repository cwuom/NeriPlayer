import Foundation

/// 测试用的临时文件夹，跟着测试一起消失，不在模拟器里越堆越多
nonisolated final class Scratch: Sendable {
    let folder = URL.temporaryDirectory.appending(path: "test-\(UUID().uuidString)", directoryHint: .isDirectory)

    init() { try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true) }
    deinit { try? FileManager.default.removeItem(at: folder) }
}
