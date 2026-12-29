import NeriCore
import SwiftUI

/// 折线、面积和环形图。出现时线从底下升上来，圆环转一圈画满
struct ModChartView: View {
    let part: ModPart.Chart
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var rise = 0.0

    var body: some View {
        let look = part.look
        Group { if look.kind == .donut { donut(look) } else { lines(look) } }
            .padding(.vertical, 5)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(verbatim: words(look)))
            .onAppear { withAnimation(reduceMotion ? nil : .smooth(duration: 0.7)) { rise = 1 } }
    }

    private func number(_ value: Double) -> String { value.formatted(.number.precision(.fractionLength(0...1))) }

    private func words(_ look: ModsChartBlock) -> String {
        if look.kind == .donut { return look.slices.map { "\($0.title) \($0.label.isEmpty ? number(Double($0.value)) + look.unit : $0.label)" }.joined(separator: ", ") }
        return look.series.map { line in
            let values = line.values.map(\.doubleValue)
            return "\(line.title) \(number(values.min() ?? 0))–\(number(values.max() ?? 0))\(look.unit)"
        }
        .joined(separator: ", ")
    }

    // MARK: 折线和面积

    private func lines(_ look: ModsChartBlock) -> some View {
        let palette = app.palette(onAccent), inks = look.series.enumerated().map { palette.ink($1.color, at: $0) }, height = CGFloat(look.height)
        return VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 8) {
                VStack(spacing: 8) {
                    ZStack {
                        VStack(spacing: 0) { ForEach(0..<4, id: \.self) { step in Rectangle().fill(.primary.opacity(0.08)).frame(height: 1); if step < 3 { Spacer(minLength: 0) } } }
                        ForEach(Array(look.series.enumerated()), id: \.offset) { index, line in
                            let values = line.values.map { ($0.doubleValue - part.low) / max(part.high - part.low, .leastNonzeroMagnitude) }
                            if look.kind == .area {
                                ModCurve(values: values, rise: rise, isClosed: true).fill(LinearGradient(colors: [inks[index].opacity(0.36), inks[index].opacity(0)], startPoint: .top, endPoint: .bottom))
                            }
                            ModCurve(values: values, rise: rise).stroke(inks[index], style: StrokeStyle(lineWidth: 2.5, lineCap: .round, lineJoin: .round))
                            if values.count <= 14 { ModDots(values: values, rise: rise).fill(inks[index]) }
                        }
                    }
                    .frame(height: height)
                    if !look.labels.isEmpty { ModChartLabels { ForEach(Array(look.labels.enumerated()), id: \.offset) { note($0.element) } } }
                }
                VStack(alignment: .leading) {
                    note(number(part.high) + look.unit)
                    Spacer(minLength: 0)
                    note(number(part.low) + look.unit)
                }
                .frame(height: height)
            }
            if look.legend, look.series.contains(where: { !$0.title.isEmpty }) {
                ModFlow(gap: 16, justify: .start, fillsWidth: true) {
                    ForEach(Array(look.series.enumerated()), id: \.offset) { index, line in if !line.title.isEmpty { legend(line.title, "", inks[index]) } }
                }
            }
        }
    }

    private func note(_ text: String) -> some View { Text(verbatim: text).font(.caption2.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1).fixedSize() }

    private func legend(_ title: String, _ value: String, _ ink: Color, lines: Int = 1) -> some View {
        HStack(spacing: 8) {
            Circle().fill(ink).frame(width: 9, height: 9)
            Text(verbatim: title).font(.footnote).lineLimit(lines)
            if !value.isEmpty { Spacer(minLength: 0); note(value) }
        }
    }

    // MARK: 环形

    private func donut(_ look: ModsChartBlock) -> some View {
        let palette = app.palette(onAccent), inks = look.slices.enumerated().map { palette.ink($1.color, at: $0) }, side = CGFloat(min(look.height, 168)), thick = side * 0.14
        let shares = part.shares.map(\.doubleValue), starts = shares.reduce(into: [0.0]) { $0.append($0.last! + $1) }
        func rows(lines: Int) -> some View {
            VStack(spacing: 8) {
                ForEach(Array(look.slices.prefix(8).enumerated()), id: \.offset) { index, slice in
                    legend(slice.title, slice.label.isEmpty ? number(Double(slice.value)) + look.unit : slice.label, inks[index], lines: lines)
                }
            }
        }
        let ring = ZStack {
            Circle().inset(by: thick / 2).stroke(.primary.opacity(0.06), lineWidth: thick)
            ForEach(Array(shares.enumerated()), id: \.offset) { index, share in
                // 每块之间留一条细缝，只有一块时不用留
                let gap = (0.02...0.98).contains(share) ? 2.5 / 360 : 0
                Circle().inset(by: thick / 2).trim(from: starts[index] * rise + gap / 2, to: max(starts[index] * rise + gap / 2, (starts[index] + share) * rise - gap / 2))
                    .stroke(inks[index], lineWidth: thick)
                    .rotationEffect(.degrees(-90))
            }
            if !look.center.isEmpty { Text(verbatim: look.center).font(.headline).multilineTextAlignment(.center).lineLimit(2).minimumScaleFactor(0.6).padding(side * 0.2) }
        }
        .frame(width: side, height: side)
        // 名字和数值旁边放不下时排到圆环下面，不然只剩数值，看不出是哪一类
        return ViewThatFits(in: .horizontal) {
            HStack(spacing: 20) {
                ring
                if look.legend { rows(lines: 1).frame(maxWidth: 280) }
                Spacer(minLength: 0)
            }
            VStack(spacing: 14) {
                ring.frame(maxWidth: .infinity)
                if look.legend { rows(lines: 2) }
            }
        }
    }
}

/// 只有一个点时在正中间
private nonisolated func chartPoints(_ values: [Double], rise: Double, in rect: CGRect) -> [CGPoint] {
    values.enumerated().map { index, value in
        CGPoint(x: values.count == 1 ? rect.midX : rect.minX + rect.width * CGFloat(index) / CGFloat(values.count - 1), y: rect.maxY - rect.height * min(1, max(0, value)) * rise)
    }
}

/// 在两个点中间水平地转弯，曲线不会冲过数据的最高和最低
private nonisolated struct ModCurve: Shape {
    let values: [Double]
    var rise: Double
    var isClosed = false
    var animatableData: Double { get { rise } set { rise = newValue } }

    func path(in rect: CGRect) -> Path {
        let points = chartPoints(values, rise: rise, in: rect)
        guard let first = points.first, let last = points.last else { return Path() }
        return Path { path in
            path.move(to: first)
            for (from, to) in zip(points, points.dropFirst()) {
                let middle = (from.x + to.x) / 2
                path.addCurve(to: to, control1: CGPoint(x: middle, y: from.y), control2: CGPoint(x: middle, y: to.y))
            }
            if isClosed {
                path.addLine(to: CGPoint(x: last.x, y: rect.maxY))
                path.addLine(to: CGPoint(x: first.x, y: rect.maxY))
                path.closeSubpath()
            }
        }
    }
}

private nonisolated struct ModDots: Shape {
    let values: [Double]
    var rise: Double
    var animatableData: Double { get { rise } set { rise = newValue } }

    func path(in rect: CGRect) -> Path {
        Path { path in chartPoints(values, rise: rise, in: rect).forEach { path.addEllipse(in: CGRect(x: $0.x - 3, y: $0.y - 3, width: 6, height: 6)) } }
    }
}

/// 每个字写在自己那个点的正下方，头尾的稍微伸出去一点。放不下时隔几个写一个，最后一个一定在
private nonisolated struct ModChartLabels: Layout {
    private static let out: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        CGSize(width: proposal.width ?? 0, height: subviews.map { $0.sizeThatFits(.unspecified).height }.max() ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        let sizes = subviews.map { $0.sizeThatFits(.unspecified) }, count = sizes.count, widest = sizes.map(\.width).max() ?? 0
        let step = count < 2 ? 1 : max(1, Int(((widest + max(0, widest / 2 - Self.out) + 8) * CGFloat(count - 1) / max(1, bounds.width)).rounded(.up)))
        for index in subviews.indices {
            let point = count == 1 ? bounds.width / 2 : bounds.width * CGFloat(index) / CGFloat(count - 1), width = sizes[index].width
            let x = min(max(point - width / 2, -Self.out), max(bounds.width - width, 0) + Self.out)
            // 不写的那几个挪到看不见的地方
            subviews[index].place(at: CGPoint(x: (count - 1 - index) % step == 0 ? bounds.minX + x : -10_000, y: bounds.minY), proposal: .unspecified)
        }
    }
}
