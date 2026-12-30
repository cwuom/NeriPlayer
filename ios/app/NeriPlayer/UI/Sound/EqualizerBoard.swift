import SwiftUI

/// 十段滑块，背后画着实际的频率曲线，耳机校正和高低音也算在里面
struct EqualizerBoard: View {
    @Binding var levels: [Float]
    /// 整套音效合起来的曲线，单位分贝
    let curve: [Double]
    @State private var dragging: Int?

    private let height: CGFloat = 180
    private static let limit = CGFloat(SoundShape.bandLimit)

    var body: some View {
        VStack(spacing: 8) {
            ZStack {
                ResponseCurve(values: curve, closed: true).fill(.tint.opacity(0.12))
                Rectangle().fill(.quaternary).frame(height: 1)
                ResponseCurve(values: curve, closed: false).stroke(.tint, style: .init(lineWidth: 2, lineCap: .round, lineJoin: .round))
                HStack(spacing: 0) {
                    ForEach(levels.indices, id: \.self) { band in handle(band, gain: levels[band]) }
                }
            }
            .frame(height: height)
            HStack(spacing: 0) {
                ForEach(levels.indices, id: \.self) { band in
                    Text(verbatim: dragging == band ? SoundFormat.signed(levels[band]) : label(SoundShape.bands[band]))
                        .font(.caption2.weight(dragging == band ? .bold : .regular).monospacedDigit())
                        .foregroundStyle(dragging == band ? .primary : .secondary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.5)
                        .padding(.horizontal, 2)
                        .frame(maxWidth: .infinity)
                }
            }
        }
        .padding(.vertical, 6)
        .haptic(.selection, trigger: levels.map { $0.rounded() })
    }

    private func handle(_ band: Int, gain: Float) -> some View {
        let travel = height - 26
        return ZStack {
            Capsule().fill(.tertiary).frame(width: 3)
            Circle()
                .fill(.background)
                .overlay { Circle().strokeBorder(.tint, lineWidth: 3) }
                .frame(width: 22, height: 22)
                .scaleEffect(dragging == band ? 1.25 : 1)
                .offset(y: -CGFloat(gain) / Self.limit * travel / 2)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .contentShape(.rect)
        .animation(Motion.snappy, value: dragging)
        .gesture(
            DragGesture(minimumDistance: 4)
                .onChanged { value in
                    dragging = band
                    set(band, Self.limit * (1 - 2 * (value.location.y - 13) / travel))
                }
                .onEnded { _ in dragging = nil }
        )
        .onTapGesture(count: 2) { withAnimation(Motion.snappy) { set(band, 0) } }
        .accessibilityElement()
        .accessibilityLabel("\(label(SoundShape.bands[band])) Hz")
        .accessibilityValue(Text(verbatim: SoundFormat.decibels(gain)))
        .accessibilityAdjustableAction { set(band, CGFloat(gain) + ($0 == .increment ? 1 : -1)) }
    }

    private func set(_ band: Int, _ gain: CGFloat) {
        let next = Float((max(-Self.limit, min(Self.limit, gain)) * 2).rounded() / 2)
        if levels[band] != next { levels[band] = next }
    }

    private func label(_ frequency: Float) -> String {
        frequency >= 1000 ? "\(Int(frequency / 1000))k" : "\(Int(frequency))"
    }
}

/// 频率响应曲线。横轴和十个滑块对齐，换预设时整条线平滑过渡。
/// 数值按 20 赫兹到 2 万赫兹对数等分
nonisolated struct ResponseCurve: Shape {
    var values: [Double]
    let closed: Bool

    var animatableData: CurvePoints {
        get { CurvePoints(values: values) }
        set { values = newValue.values }
    }

    func path(in rect: CGRect) -> Path {
        guard values.count > 1 else { return Path() }
        let slot = rect.width / CGFloat(SoundShape.bands.count), travel = rect.height - 26
        let low = log2(Double(SoundShape.bands[0])), octaves = log2(Double(SoundShape.bands[SoundShape.bands.count - 1])) - low
        var points: [CGPoint] = []
        for (index, value) in values.enumerated() {
            let octave = log2(20) + log2(1000) * Double(index) / Double(values.count - 1)
            let x = slot / 2 + CGFloat((octave - low) / octaves) * (rect.width - slot)
            let y = rect.midY - CGFloat(max(-15, min(15, value))) / CGFloat(SoundShape.bandLimit) * travel / 2
            points.append(CGPoint(x: x, y: y))
        }
        // 只画两端滑块之间，外面没有刻度可看
        let edge = slot / 2 - 1
        let visible = points.filter { $0.x >= edge && $0.x <= rect.width - edge }
        guard let first = visible.first, let last = visible.last else { return Path() }
        return Path { path in
            path.move(to: closed ? CGPoint(x: first.x, y: rect.midY) : first)
            visible.forEach { path.addLine(to: $0) }
            if closed {
                path.addLine(to: CGPoint(x: last.x, y: rect.midY))
                path.closeSubpath()
            }
        }
    }
}

nonisolated struct CurvePoints: VectorArithmetic {
    var values: [Double]

    static var zero: CurvePoints { CurvePoints(values: []) }
    static func + (a: Self, b: Self) -> Self { combine(a, b, +) }
    static func - (a: Self, b: Self) -> Self { combine(a, b, -) }
    mutating func scale(by factor: Double) { for index in values.indices { values[index] *= factor } }
    var magnitudeSquared: Double { values.reduce(0) { $0 + $1 * $1 } }

    private static func combine(_ a: Self, _ b: Self, _ change: (Double, Double) -> Double) -> Self {
        if a.values.isEmpty { return CurvePoints(values: b.values.map { change(0, $0) }) }
        if b.values.isEmpty { return a }
        return CurvePoints(values: zip(a.values, b.values).map(change))
    }
}
