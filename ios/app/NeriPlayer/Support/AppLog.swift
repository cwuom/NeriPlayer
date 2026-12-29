import Foundation
import MetricKit
import NeriCore
import OSLog

/// 应用自己的运行日志，和系统隔天送来的崩溃记录
nonisolated enum AppLog {
    static let subsystem = "moe.ouom.neriplayer"
    static let app = Logger(subsystem: subsystem, category: "app")

    struct Line: Identifiable, Sendable {
        let id: Int
        let date: Date
        let category: String
        let isError: Bool
        let text: String
    }

    /// 核心里的后台任务意外失败时只停掉那一个，写进日志，应用接着用。要在用到核心之前调用
    static func surviveCoreErrors() {
        UnexpectedErrorsKt.surviveUnexpectedErrors { what in app.fault("a background job failed: \(what, privacy: .public)") }
    }

    static let crashFolder = URL.applicationSupportDirectory.appending(path: "crashes", directoryHint: .isDirectory)

    /// 从这次打开应用算起，新的在前
    @concurrent
    static func lines() async -> [Line] {
        guard let store = try? OSLogStore(scope: .currentProcessIdentifier),
              let entries = try? store.getEntries(matching: NSPredicate(format: "subsystem == %@", subsystem)) else { return [] }
        let found = entries.compactMap { $0 as? OSLogEntryLog }.suffix(2_000).enumerated().map { index, entry in
            Line(id: index, date: entry.date, category: entry.category, isError: entry.level == .error || entry.level == .fault, text: entry.composedMessage)
        }
        return found.reversed()
    }

    static func crashes() -> [URL] {
        ((try? FileManager.default.contentsOfDirectory(at: crashFolder, includingPropertiesForKeys: nil)) ?? []).sorted { $0.lastPathComponent > $1.lastPathComponent }
    }

    /// 写成一个文件交给用户自己发，应用不会往外传
    static func export(_ lines: [Line]) -> URL? {
        let info = ProcessInfo.processInfo
        let head = "NeriPlayer \(AppVersion.number) (\(AppVersion.build)), iOS \(info.operatingSystemVersionString)\n\n"
        let text = lines.reversed().map { "\($0.date.ISO8601Format()) [\($0.category)]\($0.isError ? " !" : "") \($0.text)" }.joined(separator: "\n")
        let url = URL.temporaryDirectory.appending(path: "NeriPlayer-log.txt")
        return (try? Data((head + text).utf8).write(to: url, options: .atomic)) == nil ? nil : url
    }
}

/// 反馈问题时用来认是哪一份安装包。发布的包写着提交和打包时间，自己编译的只有构建号
nonisolated enum AppVersion {
    static let number = info("CFBundleShortVersionString")
    static let build = [info("NeriBuildVersion"), info("CFBundleVersion")].first { !$0.isEmpty } ?? ""

    /// 换了安装包就会变。自己编译的构建号总是一样，所以看的是程序文件的时间
    static let installed: String = {
        let date = Bundle.main.executableURL.flatMap { try? $0.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate }
        return "\(number)-\(Int(date?.timeIntervalSince1970 ?? 0))"
    }()

    private static func info(_ key: String) -> String { Bundle.main.object(forInfoDictionaryKey: key) as? String ?? "" }
}

nonisolated final class CrashReceiver: NSObject, MXMetricManagerSubscriber, Sendable {
    static let shared = CrashReceiver()

    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        let manager = FileManager.default
        try? manager.createDirectory(at: AppLog.crashFolder, withIntermediateDirectories: true)
        for payload in payloads where !(payload.crashDiagnostics ?? []).isEmpty || !(payload.hangDiagnostics ?? []).isEmpty {
            let name = payload.timeStampEnd.ISO8601Format().replacing(":", with: "-")
            try? payload.jsonRepresentation().write(to: AppLog.crashFolder.appending(path: "\(name).json"), options: .atomic)
        }
        AppLog.crashes().dropFirst(5).forEach { try? manager.removeItem(at: $0) }
    }
}
