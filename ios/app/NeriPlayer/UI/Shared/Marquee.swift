import SwiftUI

/// 放不下就慢慢滚一遍再停一会儿的单行字；放得下、开了“减弱动态效果”或暂停时不动
struct Marquee: View {
    let text: String
    var isRunning = true
    @State private var available: CGFloat = 0
    @State private var needed: CGFloat = 0
    @State private var isAtSecond = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private static let gap: CGFloat = 48

    private var overflows: Bool { needed > available + 1 && available > 0 }
    private var moves: Bool { overflows && isRunning && !reduceMotion }

    var body: some View {
        // 占位的这份负责高度和对齐，多出来的字在它上面滚
        Text(verbatim: text).lineLimit(1).opacity(moves ? 0 : 1)
            .frame(maxWidth: .infinity, alignment: .leading)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { available = $0 }
            .background(alignment: .leading) {
                Text(verbatim: text).lineLimit(1).fixedSize().hidden().onGeometryChange(for: CGFloat.self) { $0.size.width } action: { needed = $0 }
            }
            .overlay(alignment: .leading) {
                if moves {
                    HStack(spacing: Self.gap) {
                        Text(verbatim: text).fixedSize()
                        Text(verbatim: text).fixedSize()
                    }
                    .offset(x: isAtSecond ? -(needed + Self.gap) : 0)
                    .task(id: text) { await scroll() }
                }
            }
            .mask {
                HStack(spacing: 0) {
                    Color.black
                    if moves { LinearGradient(colors: [.black, .clear], startPoint: .leading, endPoint: .trailing).frame(width: 18) }
                }
                .padding(.vertical, -4)
            }
            .accessibilityElement()
            .accessibilityLabel(Text(verbatim: text))
    }

    private func scroll() async {
        let duration = Double(needed + Self.gap) / 34
        while !Task.isCancelled {
            var still = Transaction()
            still.disablesAnimations = true
            withTransaction(still) { isAtSecond = false }
            try? await Task.sleep(for: .seconds(2.4))
            guard !Task.isCancelled else { return }
            withAnimation(.linear(duration: duration)) { isAtSecond = true }
            try? await Task.sleep(for: .seconds(duration))
        }
    }
}
