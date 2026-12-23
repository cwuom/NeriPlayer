import Foundation
import Testing

/// 编译器查不出来、只有点到才会发现的写法
struct SourceRulesTests {
    /// 系统弹窗只在弹出的那一刻看按钮能不能点，之后打了字也不会再变。没填名字时让核心报错就好
    @Test func alertButtonsAreNeverDisabled() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "NeriPlayer")
        let files = try #require(FileManager.default.enumerator(at: app, includingPropertiesForKeys: nil)).compactMap { $0 as? URL }.filter { $0.pathExtension == "swift" }
        #expect(files.count > 100)
        for file in files {
            let lines = try String(contentsOf: file, encoding: .utf8).components(separatedBy: "\n")
            for (index, line) in lines.enumerated() where line.contains(".alert(") {
                let indent = line.prefix { $0 == " " }.count
                // 弹窗的内容缩进比它自己深，回到同一层就结束了
                let body = lines[(index + 1)...].prefix { $0.isEmpty || $0.prefix { $0 == " " }.count > indent }
                #expect(!body.contains { $0.contains(".disabled(") }, "\(file.lastPathComponent):\(index + 1)")
            }
        }
    }
}
