import Charts
import SwiftUI

/// 每天用了多少流量，缓存又省下了多少
struct TrafficPage: View {
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var scenePhase
    @State private var days: [TrafficMeter.Day] = []
    @State private var span = 7
    @State private var asksClear = false

    private static let wifi = Color(light: 0x2A78D6, dark: 0x4C93EE)
    private static let cellular = Color(light: 0xD9691E, dark: 0xD97A35)

    private struct Bar: Identifiable {
        let date: Date
        let isCellular: Bool
        let bytes: Int64
        var id: String { "\(date.timeIntervalSince1970)\(isCellular)" }
    }

    var body: some View {
        let shown = shownDays
        let wifi = shown.reduce(0) { $0 + $1.wifiBytes }, cellular = shown.reduce(0) { $0 + $1.cellularBytes }
        let saved = shown.reduce(0) { $0 + $1.saved }, played = shown.reduce(0) { $0 + $1.bytes(.playback) }
        Form {
            Section {
                Picker("时间", selection: $span) {
                    Text("7 天").tag(7)
                    Text("30 天").tag(30)
                    Text("累计").tag(0)
                }
                .pickerStyle(.segmented)
                .listRowBackground(Color.clear)
                .listRowInsets(.init())
            }
            Section {
                VStack(alignment: .leading, spacing: 14) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("一共用了").font(.subheadline).foregroundStyle(.secondary)
                        Text(size(wifi + cellular)).font(.system(size: 34, weight: .bold, design: .rounded)).contentTransition(.numericText())
                    }
                    if span > 0 { chart(shown) }
                    // 一行放不下时上下排
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 18) { legends(wifi, cellular) }
                        VStack(alignment: .leading, spacing: 6) { legends(wifi, cellular) }
                    }
                }
                .padding(.vertical, 6)
            }
            Section("用在哪里") {
                row("听歌", "play.circle", played)
                row("下载歌曲", "arrow.down.circle", shown.reduce(0) { $0 + $1.bytes(.download) })
                row("封面和图片", "photo", shown.reduce(0) { $0 + $1.bytes(.cover) })
                row("歌单、歌词等", "text.alignleft", shown.reduce(0) { $0 + $1.bytes(.content) })
                row("云同步", "arrow.triangle.2.circlepath", shown.reduce(0) { $0 + $1.bytes(.sync) })
                row("模组", "puzzlepiece.extension", shown.reduce(0) { $0 + $1.bytes(.mods) })
                row("一起听", "person.2", shown.reduce(0) { $0 + $1.bytes(.rooms) })
            }
            Section {
                row("缓存省下的流量", "leaf", saved)
                if saved + played > 0 {
                    LabeledContent { Text(Double(saved) / Double(saved + played), format: .percent.precision(.fractionLength(0))) } label: { Label("从缓存播放的比例", systemImage: "chart.pie") }
                }
            } footer: { Text("再听一遍听过的歌时直接从本机读，不重新下载。这些数字只存在这台设备上，和运营商的计费会有出入。") }
            Section { Button("清空流量统计", role: .destructive) { asksClear = true }.disabled(days.isEmpty) }
                .confirmationDialog("清空流量统计？", isPresented: $asksClear, titleVisibility: .visible) {
                    Button("清空", role: .destructive) {
                        TrafficMeter.shared.clear()
                        withAnimation(Motion.gentle) { days = [] }
                    }
                }
        }
        .animation(Motion.gentle, value: span)
        .navigationTitle("流量统计")
        .navigationBarTitleDisplayMode(.inline)
        // 边听边下时数字一直在涨，停在这一页也看得到。锁着屏时不用看，切到后台时另外会存一次
        .task(id: scenePhase == .background) {
            guard scenePhase != .background else { return }
            while !Task.isCancelled {
                app.saveTraffic()
                let found = TrafficMeter.shared.snapshot()
                if found != days { withAnimation(days.isEmpty ? nil : Motion.gentle) { days = found } }
                try? await Task.sleep(for: .seconds(2))
            }
        }
    }

    private var shownDays: [TrafficMeter.Day] {
        guard span > 0, let first = Calendar.current.date(byAdding: .day, value: 1 - span, to: .now) else { return days }
        let start = TrafficMeter.name(of: first)
        return days.filter { $0.id >= start }
    }

    private func chart(_ shown: [TrafficMeter.Day]) -> some View {
        let calendar = Calendar.current, today = calendar.startOfDay(for: .now)
        let found = Dictionary(shown.map { ($0.id, $0) }, uniquingKeysWith: { $1 })
        let dates = (0..<span).reversed().compactMap { calendar.date(byAdding: .day, value: -$0, to: today) }
        let bars = dates.flatMap { date in
            let day = found[TrafficMeter.name(of: date)]
            return [Bar(date: date, isCellular: false, bytes: day?.wifiBytes ?? 0), Bar(date: date, isCellular: true, bytes: day?.cellularBytes ?? 0)]
        }
        return Chart(bars) { bar in
            BarMark(x: .value("日期", bar.date, unit: .day), y: .value("流量", bar.bytes), width: .ratio(span > 7 ? 0.7 : 0.5))
                .foregroundStyle(bar.isCellular ? Self.cellular : Self.wifi)
                .accessibilityLabel(Text(bar.date, format: .dateTime.month().day()))
                .accessibilityValue("\(bar.isCellular ? String(localized: "移动网络") : "Wi‑Fi") \(size(bar.bytes))")
        }
        // 不写明范围的话，最后一天只留半格
        .chartXScale(domain: dates[0]...(calendar.date(byAdding: .day, value: 1, to: today) ?? today))
        .chartXAxis {
            // 标在每天的正午，也就是柱子正下方；交给系统居中的话最后一天会偏
            AxisMarks(values: (span > 7 ? stride(from: 0, to: dates.count, by: 7).map { dates[$0] } : dates).map { $0.addingTimeInterval(43_200) }) { _ in
                AxisValueLabel(format: span > 7 ? .dateTime.month(.defaultDigits).day() : .dateTime.weekday(.narrow), anchor: .top, horizontalSpacing: 0)
            }
        }
        .chartYAxis {
            AxisMarks(position: .trailing, values: .automatic(desiredCount: 3)) { value in
                AxisGridLine(stroke: .init(lineWidth: 0.5)).foregroundStyle(.quaternary)
                AxisValueLabel { if let bytes = value.as(Int64.self) { Text(size(bytes)) } }
            }
        }
        .frame(height: 150)
    }

    @ViewBuilder
    private func legends(_ wifi: Int64, _ cellular: Int64) -> some View {
        legend("Wi‑Fi", Self.wifi, wifi)
        legend("移动网络", Self.cellular, cellular)
    }

    private func legend(_ title: LocalizedStringKey, _ color: Color, _ bytes: Int64) -> some View {
        HStack(spacing: 6) {
            RoundedRectangle(cornerRadius: 2.5).fill(color).frame(width: 10, height: 10)
            Text(title).foregroundStyle(.secondary)
            Text(size(bytes)).monospacedDigit()
        }
        .font(.footnote)
        .accessibilityElement(children: .combine)
    }

    private func row(_ title: LocalizedStringKey, _ symbol: String, _ bytes: Int64) -> some View {
        LabeledContent { Text(size(bytes)).monospacedDigit() } label: { Label(title, systemImage: symbol) }
    }

    private func size(_ bytes: Int64) -> String { bytes.formatted(.byteCount(style: .file, spellsOutZero: false)) }
}
