import NeriCore
import SwiftUI

/// 情绪的小图形：五根音柱排出它在进度条上隆起的轮廓，不只靠颜色区分
struct MoodGlyph: View {
    let mood: Mood

    var body: some View {
        Canvas { context, size in
            let count = 5, bar = size.width / Double(count * 2 - 1)
            var path = Path()
            for index in 0..<count {
                let lift = mood.swell.lift(at: (Double(index) + 0.5) / Double(count)), half = (size.height - bar) / 2 * (0.15 + 0.85 * lift)
                let x = bar * (Double(index) * 2 + 0.5)
                path.move(to: CGPoint(x: x, y: size.height / 2 - half))
                path.addLine(to: CGPoint(x: x, y: size.height / 2 + half))
            }
            context.stroke(path, with: .color(mood.color), style: .init(lineWidth: bar, lineCap: .round))
        }
        .frame(width: 15, height: 12)
        .accessibilityHidden(true)
    }
}

/// 情绪标签。字始终用正文色保证看得清，颜色只在图形和底色上
struct MoodChip: View {
    let mood: Mood
    var share: Double?
    var isSelected = false

    var body: some View {
        HStack(spacing: 6) {
            MoodGlyph(mood: mood)
            Text(mood.title).fontWeight(isSelected ? .semibold : .medium)
            if let share { Text(share, format: .percent.precision(.fractionLength(0))).foregroundStyle(.secondary).monospacedDigit() }
        }
        .font(.footnote)
        .padding(.horizontal, 11)
        .frame(minHeight: 32)
        .background(mood.color.opacity(isSelected ? 0.32 : 0.14), in: .capsule)
        .contentShape(.capsule)
        .accessibilityElement(children: .combine)
    }
}

/// 一段时间的情绪起伏：宽度是听的占比，每种情绪按自己的轮廓隆起，和进度条上的高潮同一套形状
struct MoodSpectrum: View {
    let parts: [(mood: Mood, share: Double)]
    /// 太小的几种并在一起占的份
    let rest: Double
    @Binding var selection: Mood?
    @State private var width: CGFloat = 0

    private nonisolated struct Band: Equatable, Sendable { var mood: Mood?; var start: Double; var end: Double }

    private var bands: [Band] {
        let total = parts.reduce(rest) { $0 + $1.share }
        guard total > 0 else { return [] }
        var cursor = 0.0, bands: [Band] = []
        for part in parts {
            bands.append(Band(mood: part.mood, start: cursor, end: cursor + part.share / total))
            cursor = bands[bands.count - 1].end
        }
        if rest > 0 { bands.append(Band(mood: nil, start: cursor, end: 1)) } else if !bands.isEmpty { bands[bands.count - 1].end = 1 }
        return bands
    }

    var body: some View {
        let bands = bands
        Wave(bands: bands)
            .fill(LinearGradient(stops: stops(bands), startPoint: .leading, endPoint: .trailing))
            .frame(height: 56)
            .contentShape(.rect)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            .onTapGesture { point in
                let fraction = point.x / max(1, width)
                guard let mood = bands.first(where: { fraction <= $0.end })?.mood else { return }
                selection = selection == mood ? nil : mood
            }
            .animation(Motion.gentle, value: selection)
            .accessibilityHidden(true)
    }

    /// 相邻两种在交界处晕开
    private func stops(_ bands: [Band]) -> [Gradient.Stop] {
        let blend = 0.16
        return bands.indices.flatMap { index -> [Gradient.Stop] in
            let band = bands[index], soft = (band.end - band.start) * blend
            let base = band.mood?.color ?? Color.primary.opacity(0.22)
            let color = selection == nil || selection == band.mood ? base : base.opacity(0.32)
            return [
                .init(color: color, location: index == 0 ? 0 : band.start + soft),
                .init(color: color, location: index == bands.count - 1 ? 1 : band.end - soft)
            ]
        }
    }

    private nonisolated struct Wave: Shape {
        let bands: [Band]

        func path(in rect: CGRect) -> Path {
            guard !bands.isEmpty, rect.width > 0 else { return Path() }
            let still = 0.3, full = 0.12, cap = rect.height * still / 2
            func half(_ x: CGFloat) -> CGFloat {
                let fraction = x / rect.width
                guard let band = bands.first(where: { fraction <= $0.end }) else { return cap }
                let width = band.end - band.start
                // 很窄的一段隆不高，不然会变成一根尖刺
                let lift = width > 0 ? (band.mood?.swell ?? .bloom).lift(at: (fraction - band.start) / width) * smooth(width / full) : 0
                let tall = (still + (1 - still) * lift) * rect.height / 2, edge = min(x, rect.width - x)
                guard edge < cap else { return tall }
                let drop = cap - edge
                return tall * max(0, 1 - drop * drop / (cap * cap)).squareRoot()
            }
            let points: [CGFloat] = Array(stride(from: 0, to: rect.width, by: 1)) + [rect.width]
            let heights = points.map { half($0) }
            var path = Path()
            path.move(to: CGPoint(x: 0, y: rect.midY))
            for (x, y) in zip(points, heights) { path.addLine(to: CGPoint(x: x, y: rect.midY - y)) }
            for (x, y) in zip(points, heights).reversed() { path.addLine(to: CGPoint(x: x, y: rect.midY + y)) }
            path.closeSubpath()
            return path
        }
    }
}
