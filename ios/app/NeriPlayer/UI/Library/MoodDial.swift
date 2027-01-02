import SwiftUI

/// 选心情的转盘，像相机的模式那一排：左右滑，停在正中的就是选中的，也能直接点旁边的字
struct MoodDial: View {
    let stage: MoodStage
    let words: [LocalizedStringResource]
    let selection: Int
    let choose: (Int) -> Void
    /// 字换成大字号时，转盘跟着长高
    @ScaledMetric(relativeTo: .title) private var height: CGFloat = 46
    /// 一格有多宽，由最长的那个词定，语言不同差得很远
    @State private var widest: CGFloat = 60

    var body: some View {
        GeometryReader { proxy in
            // 太宽时两边的字露不出来，就不知道还能滑
            let width = proxy.size.width, slot = min(max(widest * 0.84 + 18, 84), max(84, width * 0.56))
            Dial(stage: stage, words: words, selection: selection, slot: slot, width: width, choose: choose)
        }
        .frame(height: height)
        .background {
            ZStack { ForEach(words.indices, id: \.self) { Text(words[$0]).font(Self.font).fixedSize() } }
                .hidden()
                .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { widest = $0 }
                .accessibilityHidden(true)
        }
    }

    fileprivate static let font = Font.title.weight(.bold)
}

private struct Dial: View {
    let stage: MoodStage
    let words: [LocalizedStringResource]
    let selection: Int
    let slot: CGFloat
    let width: CGFloat
    let choose: (Int) -> Void
    @State private var shown: Int?
    /// 正中的是第几个，换了一个就轻轻震一下
    @State private var nearest: Int
    @State private var isTouching = false

    init(stage: MoodStage, words: [LocalizedStringResource], selection: Int, slot: CGFloat, width: CGFloat, choose: @escaping (Int) -> Void) {
        (self.stage, self.words, self.selection, self.slot, self.width, self.choose) = (stage, words, selection, slot, width, choose)
        _shown = State(initialValue: selection)
        _nearest = State(initialValue: selection)
    }

    var body: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 0) {
                ForEach(words.indices, id: \.self) { index in
                    Button { turn(to: index) } label: {
                        Text(words[index])
                            .font(MoodDial.font)
                            .lineLimit(1)
                            .minimumScaleFactor(0.4)
                            .frame(width: slot)
                            .frame(maxHeight: .infinity)
                            .contentShape(.rect)
                            .visualEffect { [slot] content, proxy in
                                let middle = proxy.bounds(of: .scrollView(axis: .horizontal))?.midX ?? proxy.size.width / 2
                                let away = min(1, abs(middle - proxy.size.width / 2) / slot)
                                return content.scaleEffect(1 - 0.42 * away).opacity(1 - 0.5 * away)
                            }
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(index == selection ? .isSelected : [])
                }
            }
            .scrollTargetLayout()
        }
        .contentMargins(.horizontal, (width - slot) / 2, for: .scrollContent)
        .scrollTargetBehavior(.viewAligned)
        .scrollPosition(id: $shown, anchor: .center)
        .scrollIndicators(.hidden)
        .onScrollGeometryChange(for: Double.self) { [slot] in ($0.contentOffset.x + $0.contentInsets.leading) / slot } action: { _, at in
            moved(to: min(Double(words.count - 1), max(0, at)))
        }
        .onScrollPhaseChange { _, phase in
            isTouching = phase == .interacting || phase == .decelerating
            // 松手停稳才算选好，路过的不算
            if phase == .idle, nearest != selection { choose(nearest) }
        }
        // 两边淡出去，不在卡片边上硬切一刀
        .mask { LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.16), .init(color: .black, location: 0.84), .init(color: .clear, location: 1)], startPoint: .leading, endPoint: .trailing) }
        .haptic(.selection, trigger: nearest) { _, _ in isTouching }
        .onChange(of: selection) { _, index in if index != nearest { withAnimation(Motion.gentle) { shown = index } } }
        // 换了字号、转了屏幕以后，停回原来那个
        .onChange(of: [width, slot]) {
            shown = nil
            Task { shown = selection }
        }
    }

    private func turn(to index: Int) {
        withAnimation(Motion.gentle) { shown = index }
        if index != selection { choose(index) }
    }

    private func moved(to position: Double) {
        let whole = position.rounded()
        // 停下来时会差一点点，当成正好
        stage.turn(to: abs(position - whole) < 0.01 ? whole : position)
        if Int(whole) != nearest { nearest = Int(whole) }
    }
}
