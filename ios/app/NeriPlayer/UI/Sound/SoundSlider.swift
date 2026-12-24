import SwiftUI

/// 音效页里的一行滑块：名字、数值、说明。改过之后右边出现还原按钮
struct SoundSlider: View {
    let title: LocalizedStringResource
    var note: LocalizedStringResource?
    @Binding var value: Float
    var range: ClosedRange<Float> = 0...1
    var step: Float = 0.05
    var standard: Float = 0
    var format: (Float) -> String = SoundFormat.percent

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                Text(title)
                Spacer(minLength: 8)
                if abs(value - standard) > step / 4 {
                    Button("还原", systemImage: "arrow.uturn.backward.circle.fill") { withAnimation(Motion.snappy) { value = standard } }
                        .labelStyle(.iconOnly)
                        .symbolRenderingMode(.hierarchical)
                        .buttonStyle(.borderless)
                        .foregroundStyle(.secondary)
                        .transition(.scale.combined(with: .opacity))
                }
                Text(verbatim: format(value)).font(.subheadline.monospacedDigit()).foregroundStyle(.secondary).contentTransition(.numericText(value: Double(value)))
            }
            .animation(Motion.snappy, value: abs(value - standard) > step / 4)
            Slider(value: .init(get: { value }, set: { set($0) }), in: range) { Text(title) }
                .accessibilityValue(Text(verbatim: format(value)))
            if let note { Text(note).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
        }
        .padding(.vertical, 2)
    }

    /// 靠近标准值时吸过去，不然很难对准
    private func set(_ raw: Float) {
        let snapped = (raw / step).rounded() * step
        let next = abs(raw - standard) < (range.upperBound - range.lowerBound) * 0.012 ? standard : min(range.upperBound, max(range.lowerBound, snapped))
        if next != value { value = next }
    }
}

nonisolated enum SoundFormat {
    static func percent(_ value: Float) -> String { "\(Int((value * 100).rounded()))%" }

    static func decibels(_ value: Float) -> String {
        let text = value.formatted(.number.precision(.fractionLength(0...1)).sign(strategy: .always(includingZero: false)))
        return "\(text) dB"
    }

    static func frequency(_ value: Float) -> String {
        value >= 1000 ? "\((value / 1000).formatted(.number.precision(.fractionLength(0...2)))) kHz" : "\(Int(value.rounded())) Hz"
    }

    static func milliseconds(_ value: Float) -> String { "\(value.formatted(.number.precision(.fractionLength(0...1)))) ms" }
    static func ratio(_ value: Float) -> String { "\(value.formatted(.number.precision(.fractionLength(0...1)))) : 1" }
    static func multiplier(_ value: Float) -> String { "\(value.formatted(.number.precision(.fractionLength(0...2))))×" }
    static func signed(_ value: Float) -> String { value.formatted(.number.precision(.fractionLength(0...1)).sign(strategy: .always(includingZero: false))) }
}

/// 分区自己的开关，关掉时下面的滑块变灰但数值留着
struct SoundSection<Content: View>: View {
    let isOn: Bool
    @ViewBuilder let content: Content

    var body: some View { content.disabled(!isOn).opacity(isOn ? 1 : 0.45).animation(Motion.gentle, value: isOn) }
}
