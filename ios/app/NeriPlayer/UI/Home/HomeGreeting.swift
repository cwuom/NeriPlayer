import SwiftUI

/// 首页的大标题。每次打开应用随机挑一个，中途不换
enum HomeTitle {
    static let current: LocalizedStringKey = ["音理音理!!", "音理音理~", "NeriPlayer"].randomElement() ?? "NeriPlayer"
}

/// 大标题下面的问候和日期，跟着时间走
struct HomeGreeting: View {
    @Environment(\.locale) private var locale
    /// 白天的问候带不带语气，这次打开期间不变
    private static let tone = Int.random(in: 0..<3)

    /// 按钟点分，深夜不寒暄，提醒休息
    nonisolated enum Period: Equatable {
        case morning, noon, afternoon, evening, lateEvening, midnight

        init(hour: Int) {
            self = switch hour {
            case 5...10: .morning
            case 11...12: .noon
            case 13...17: .afternoon
            case 18...22: .evening
            case 23: .lateEvening
            default: .midnight
            }
        }

        var text: LocalizedStringResource {
            switch self {
            case .morning: "早上好"
            case .noon: "午安"
            case .afternoon: "下午好"
            case .evening: "晚上好"
            case .lateEvening: "夜深了"
            case .midnight: "夜深了，记得早点休息"
            }
        }

        var hasTone: Bool { self != .lateEvening && self != .midnight }
    }

    var body: some View {
        TimelineView(.everyMinute) { context in
            Text(verbatim: line(context.date)).font(.subheadline.weight(.medium)).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.8)
        }
    }

    private func line(_ now: Date) -> String {
        let period = Period(hour: Calendar.current.component(.hour, from: now))
        let tone = !period.hasTone || Self.tone == 0 ? "" : Self.tone == 1 ? String(localized: "～") : String(localized: "！")
        // 全角标点右边自带空白
        let gap = tone == "！" || tone == "～" ? "" : " "
        return "\(String(localized: period.text))\(tone)\(gap)· \(now.formatted(.dateTime.month().day().weekday(.wide).locale(locale)))"
    }
}
