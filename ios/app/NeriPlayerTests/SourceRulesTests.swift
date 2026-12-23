import Foundation
import Testing

/// 编译器查不出来、只有点到才会发现的写法
struct SourceRulesTests {
    /// 系统弹窗只在弹出的那一刻看按钮能不能点，之后打了字也不会再变。没填名字时让核心报错就好
    @Test func alertButtonsAreNeverDisabled() throws {
        for alert in try alerts() { #expect(!alert.body.contains(".disabled("), "\(alert.place)") }
    }

    /// 和底部弹出的确认不同，系统弹窗不会自己补一个“取消”，漏写就只能照做
    @Test func alertsThatDestroyCanBeCancelled() throws {
        for alert in try alerts() where alert.body.contains("role: .destructive") { #expect(alert.body.contains("role: .cancel"), "\(alert.place)") }
    }

    private func alerts() throws -> [(place: String, body: String)] {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "NeriPlayer")
        let files = try #require(FileManager.default.enumerator(at: app, includingPropertiesForKeys: nil)).compactMap { $0 as? URL }.filter { $0.pathExtension == "swift" }
        #expect(files.count > 100)
        return try files.flatMap { file in
            let lines = try String(contentsOf: file, encoding: .utf8).components(separatedBy: "\n")
            return lines.indices.filter { lines[$0].contains(".alert(") }.map { index in
                let indent = lines[index].prefix { $0 == " " }.count
                // 弹窗的内容缩进比它自己深，回到同一层就结束了
                let body = lines[(index + 1)...].prefix { $0.isEmpty || $0.prefix { $0 == " " }.count > indent }
                return ("\(file.lastPathComponent):\(index + 1)", body.joined(separator: "\n"))
            }
        }
    }
}
