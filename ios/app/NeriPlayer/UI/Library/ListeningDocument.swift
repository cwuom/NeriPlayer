import CoreTransferable
import NeriCore
import UniformTypeIdentifiers

/// 导出的听歌报告，内容和安卓的 Markdown 报告一致
struct ListeningDocument: Transferable {
    let period: ListeningPeriod
    /// 报告里写的是按时长排的，和页面上现在怎么排没有关系，所以导出时自己去取
    let load: @Sendable () async throws -> ListeningReport

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: UTType(filenameExtension: "md") ?? .plainText) { document in
            Data(document.markdown(of: try await document.load()).utf8)
        }
        .suggestedFileName { "\($0.name).md" }
    }

    nonisolated var name: String { "NeriPlayer-\(String(localized: "听歌报告"))" }

    func markdown(of report: ListeningReport) -> String {
        var text = "# \(String(localized: "听歌报告"))\n\n\(escape(period.title))\n"
        guard report.songCount > 0 else { return text + "\n\(String(localized: "这段时间还没有听歌"))\n" }
        text += "\n" + escape(String(localized: "听了 \(listeningTime(report.totalMs))，共播放 \(Int(report.playCount)) 次，听过 \(Int(report.songCount)) 首歌，\(Int(report.activeDays)) 天留下了收听记录。")) + "\n"
        if let best = report.songs.first { text += "\n" + escape(String(localized: "收听时间最长的歌曲是《\(best.song.title)》。")) + "\n" }
        text += "\n## \(String(localized: "收听节律"))\n\n"
        text += rhythm(of: report).map { "- \(escape($0))\n" }.joined()
        text += "\n## \(String(localized: "歌曲排行（按收听时长）"))\n\n"
        text += ranked(report.songs.map { ("\($0.song.title) — \($0.song.artist)", $0.heardMs, $0.playCount) })
        text += "\n## \(String(localized: "歌手排行（按收听时长）"))\n\n"
        text += ranked(report.artists.map { ($0.name, $0.heardMs, $0.playCount) })
        return text
    }

    private func rhythm(of report: ListeningReport) -> [String] {
        var lines = [
            String(localized: "每个收听日平均 \(listeningTime(report.averageDayMs))"),
            String(localized: "每次播放平均 \(listeningTime(report.averagePlayMs))")
        ]
        let calendar = Calendar.current
        if !period.isSingleDay, let names = peak(report.weekdays, name: { calendar.weekdaySymbols[($0 + 1) % 7] }) {
            lines.append(String(localized: "听得最多的是\(names)"))
        }
        if let names = peak(report.hours, name: { "\($0):00–\(($0 + 1) % 24):00" }) { lines.append(String(localized: "收听高峰时段：\(names)")) }
        return lines
    }

    /// 几个并列最高的都写出来
    private func peak(_ values: [KotlinLong], name: (Int) -> String) -> String? {
        let numbers = values.map(\.int64Value)
        guard let highest = numbers.max(), highest > 0 else { return nil }
        return numbers.indices.filter { numbers[$0] == highest }.map(name).formatted(.list(type: .and))
    }

    private func ranked(_ rows: [(name: String, heardMs: Int64, plays: Int32)]) -> String {
        rows.enumerated().map { index, row in
            "\(index + 1). " + escape(String(localized: "\(row.name)　\(listeningTime(row.heardMs))，播放 \(Int(row.plays)) 次")) + "\n"
        }.joined()
    }

    private func escape(_ text: String) -> String {
        text.reduce(into: "") { result, character in
            switch character {
            case "<": result += "&lt;"
            case ">": result += "&gt;"
            case "&": result += "&amp;"
            case let mark where "\\`*_{}[]()#+-.!|~".contains(mark): result += "\\\(mark)"
            case let blank where blank.isNewline: result += " "
            default: result.append(character)
            }
        }
    }
}
