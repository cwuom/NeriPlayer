import SwiftUI

/// 横着翻的内容有几页、停在哪一页。当前那页拉长成胶囊
struct PageDots: View {
    let count: Int
    let current: Int
    private static let most = 7

    var body: some View {
        let shown = min(count, Self.most), first = min(max(0, current - shown / 2), count - shown)
        HStack(spacing: 6) {
            ForEach(first..<first + shown, id: \.self) { page in
                Capsule().fill(.primary.opacity(page == current ? 0.85 : 0.16)).frame(width: page == current ? 18 : 6, height: 6)
            }
        }
        .animation(Motion.snappy, value: current)
        .frame(maxWidth: .infinity)
        .accessibilityHidden(true)
    }
}

/// 一列一列翻的内容怎么分宽度
nonisolated struct ColumnLayout: Equatable {
    var width: CGFloat = 0
    var spacing: CGFloat
    /// 同时完整露出几列
    var visible = 1

    /// `room` 是去掉两边留白以后的宽度，`least` 是一列至少要多宽
    /// `keepsWidth` 时列数再少也不把每列放大
    init(room: CGFloat, least: CGFloat, spacing: CGFloat, count: Int, keepsWidth: Bool = false) {
        self.spacing = spacing
        visible = min(max(1, Int((room + spacing) / (least + spacing))), keepsWidth ? .max : max(1, count))
        width = max(0, (room - spacing * CGFloat(visible - 1)) / CGFloat(visible))
    }

    func pages(_ count: Int) -> Int { max(1, count - visible + 1) }

    /// 滑到 `offset` 时最左边的是第几列
    func page(at offset: CGFloat, of count: Int) -> Int {
        guard width > 0 else { return 0 }
        return min(max(0, Int((offset / (width + spacing)).rounded())), pages(count) - 1)
    }
}

/// 一列一列翻的内容，下面带页码点。每列一样高，停下时总是对齐到整列
struct ColumnPager<Column: View, Sample: View>: View {
    let count: Int
    let least: CGFloat
    var spacing: CGFloat = 10
    /// 不管有几列都一样高：列宽不变，只有一页时也留着页码点的位置
    var keepsHeight = false
    @ViewBuilder let column: (Int) -> Column
    /// 和第一列一样高，只拿来量，用不着带上按钮和菜单
    @ViewBuilder let sample: () -> Sample
    @Environment(\.pageInset) private var inset
    @State private var room: CGFloat = 0
    @State private var page = 0

    var body: some View {
        let layout = ColumnLayout(room: room, least: least, spacing: spacing, count: count, keepsWidth: keepsHeight)
        VStack(spacing: 12) {
            // 和 Rail 一样先占好地方
            sample().measuring().frame(width: room > 0 ? layout.width : nil).frame(maxWidth: .infinity, alignment: .leading)
                .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { room = $0 }
                .padding(.horizontal, inset)
                .overlay { if room > 0 { strip(layout) } }
            let pages = layout.pages(count)
            if pages > 1 || keepsHeight { PageDots(count: pages, current: min(page, pages - 1)).opacity(pages > 1 ? 1 : 0) }
        }
    }

    private func strip(_ layout: ColumnLayout) -> some View {
        ScrollView(.horizontal) {
            LazyHStack(alignment: .top, spacing: spacing) {
                ForEach(0..<count, id: \.self) { column($0).frame(width: layout.width) }
            }
            .scrollTargetLayout()
        }
        .scrollTargetBehavior(.viewAligned)
        .contentMargins(.horizontal, inset, for: .scrollContent)
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
        .onScrollGeometryChange(for: Int.self) { [count] in layout.page(at: $0.contentOffset.x + $0.contentInsets.leading, of: count) } action: { page = $1 }
    }
}

extension ColumnPager where Sample == Column {
    init(count: Int, least: CGFloat, spacing: CGFloat = 10, keepsHeight: Bool = false, @ViewBuilder column: @escaping (Int) -> Column) {
        self.init(count: count, least: least, spacing: spacing, keepsHeight: keepsHeight, column: column) { column(0) }
    }
}
