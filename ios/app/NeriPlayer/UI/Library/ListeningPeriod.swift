import Foundation
import NeriCore
import SwiftUI

/// 统计看哪一段日子：按日、周、月、年翻，或者最近若干天、自选日期、全部
nonisolated struct ListeningPeriod: Hashable {
    enum Unit: CaseIterable, Identifiable {
        case day, week, month, year, all

        var id: Self { self }

        var title: LocalizedStringKey {
            switch self {
            case .day: "日"
            case .week: "周"
            case .month: "月"
            case .year: "年"
            case .all: "累计"
            }
        }

        fileprivate var component: Calendar.Component? {
            switch self {
            case .day: .day
            case .week: .weekOfYear
            case .month: .month
            case .year: .year
            case .all: nil
            }
        }
    }

    /// 自己选日期或看最近若干天时为空
    var unit: Unit? = .week
    /// 看的是哪一天所在的日、周、月、年
    private var anchor = Date.now
    private var custom: ClosedRange<Date>?
    private(set) var recentDays: Int?

    init(unit: Unit = .week) { self.unit = unit }

    static func recent(_ days: Int) -> Self {
        var period = Self()
        period.unit = nil
        period.recentDays = days
        return period
    }

    static func dates(_ range: ClosedRange<Date>) -> Self {
        var period = Self()
        period.unit = nil
        period.custom = range
        return period
    }

    /// 起止两天，全部时为空；还没过完的那一段到今天为止
    var dates: ClosedRange<Date>? {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: .now)
        if let custom { return custom }
        if let recentDays { return (calendar.date(byAdding: .day, value: 1 - recentDays, to: today) ?? today)...today }
        guard let component = unit?.component, let interval = calendar.dateInterval(of: component, for: anchor) else { return nil }
        let last = calendar.date(byAdding: .day, value: -1, to: interval.end) ?? interval.start
        return interval.start...max(interval.start, min(last, today))
    }

    var range: ListeningRange? { dates.map { ListeningRange(first: $0.lowerBound.localDay, last: $0.upperBound.localDay) } }

    var isSingleDay: Bool { dates.map { $0.lowerBound == $0.upperBound } ?? false }

    /// 时间太长时图表按月合计
    var isLong: Bool { range.map { $0.last - $0.first > 92 } ?? true }

    var canGoForward: Bool { unit?.component != nil && (dates.map { !Calendar.current.isDateInToday($0.upperBound) } ?? false) }

    func shifted(_ direction: Int) -> Self {
        guard let component = unit?.component, let start = dates?.lowerBound else { return self }
        var next = self
        next.anchor = min(.now, Calendar.current.date(byAdding: component, value: direction, to: start) ?? start)
        return next
    }

    var title: String {
        if let recentDays { return String(localized: "最近 \(recentDays) 天") }
        guard let dates else { return String(localized: "全部时间") }
        switch unit {
        case .month: return dates.lowerBound.formatted(.dateTime.year().month(.wide))
        case .year: return dates.lowerBound.formatted(.dateTime.year())
        default:
            if isSingleDay { return dates.lowerBound.formatted(.dateTime.year().month().day().weekday(.wide)) }
            return (dates.lowerBound..<dates.upperBound).formatted(.interval.year().month().day())
        }
    }
}

nonisolated extension Date {
    /// 按当地日期数的天数，直接换成 UTC 零点再除，不受时区和夏令时影响
    var localDay: Int64 {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = .gmt
        var local = Calendar(identifier: .gregorian)
        local.timeZone = .current
        let day = utc.date(from: local.dateComponents([.year, .month, .day], from: self)) ?? self
        return Int64((day.timeIntervalSince1970 / 86_400).rounded(.down))
    }
}

nonisolated extension ListeningRange {
    static func recent(_ days: Int) -> ListeningRange {
        let today = Date.now.localDay
        return ListeningRange(first: today - Int64(days) + 1, last: today)
    }
}

/// 自己选起止日期
struct DateRangeSheet: View {
    let done: (ClosedRange<Date>) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var first = Calendar.current.startOfDay(for: .now.addingTimeInterval(-29 * 86_400))
    @State private var last = Calendar.current.startOfDay(for: .now)

    var body: some View {
        NavigationStack {
            Form {
                DatePicker("开始日期", selection: $first, in: ...last, displayedComponents: .date)
                DatePicker("结束日期", selection: $last, in: first...Date.now, displayedComponents: .date)
            }
            .navigationTitle("自选日期")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") {
                        let calendar = Calendar.current
                        done(calendar.startOfDay(for: first)...calendar.startOfDay(for: last))
                        dismiss()
                    }
                }
            }
        }
        .presentationDetents([.height(260), .medium])
    }
}
