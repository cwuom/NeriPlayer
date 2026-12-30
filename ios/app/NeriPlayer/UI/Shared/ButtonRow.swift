import SwiftUI

/// 并排的几个按钮。字只占一行，一行放不下时整排改成上下排
struct ButtonRow<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) { content }
            VStack(alignment: .leading, spacing: 8) { content }
        }
        .labelStyle(SnugLabelStyle())
        .oneLine()
    }
}

/// 列表里的图标和字会按整列对齐，放在小按钮里就隔得太开
private struct SnugLabelStyle: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 5) {
            configuration.icon.accessibilityHidden(true)
            configuration.title
        }
    }
}

/// 序号那一栏就这么宽。字很大时，位数越多越不能跟着放大，不然只剩省略号
func rankSize(_ number: Int) -> DynamicTypeSize { number >= 1_000 ? .xLarge : number >= 100 ? .xxLarge : number >= 10 ? .accessibility1 : .accessibility5 }

extension View {
    /// 很小的字和箭头当按钮时，四周多留一圈也点得到。放在按钮的 `label` 里
    func easyToTap(_ extra: CGFloat = 12) -> some View { contentShape(.rect.inset(by: -extra)) }

    /// 按钮里的字不换行。和文字并排时先给按钮留够地方，换行的是旁边的文字
    func oneLine() -> some View { lineLimit(1).minimumScaleFactor(0.7).layoutPriority(1) }
}
