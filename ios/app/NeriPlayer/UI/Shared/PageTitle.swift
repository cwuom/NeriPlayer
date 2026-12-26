import SwiftUI

extension View {
    /// 标签页左上角的大标题，往下滚以后变成中间的小标题。
    ///
    /// 手机上由自己画：交给系统时，有用户遇到标题往右缩了一截，像是还给已经不在的返回按钮留着位置。
    /// - Parameters:
    ///   - buttons: 右上角有几个按钮，标题太长时让开它们
    ///   - isOwn: 左上角有按钮时交给系统排
    func pageTitle(_ title: Text, buttons: Int, isOwn: Bool = true) -> some View {
        modifier(PageTitle(title: title, buttons: buttons, isWanted: isOwn))
    }
}

private struct PageTitle: ViewModifier {
    let title: Text
    let buttons: Int
    let isWanted: Bool

    @Environment(\.horizontalSizeClass) private var sizeClass
    /// 搜索框占了标题的位置时，标题要让开。`searchable` 得写在 `pageTitle` 外面才读得到
    @Environment(\.isSearching) private var isSearching
    /// 两侧有状态栏或标签栏：手机横过来，或者折叠屏合上时
    @State private var hasSideBars = false
    @State private var isScrolled = false
    @State private var barTop: CGFloat?

    private var isOwn: Bool { isWanted && !hasSideBars && sizeClass == .compact && UIDevice.current.userInterfaceIdiom == .phone }

    func body(content: Content) -> some View {
        content
            .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top > 10 } action: { _, scrolled in
                withAnimation(.smooth(duration: 0.2)) { isScrolled = scrolled }
            }
            .onGeometryChange(for: Bool.self) { $0.safeAreaInsets.leading + $0.safeAreaInsets.trailing > 0 } action: { hasSideBars = $0 }
            .background { BarProbe { barTop = $0 }.accessibilityHidden(true) }
            .overlay { if isOwn, let barTop { large(barTop) } }
            .navigationTitle(title)
            .toolbarTitleDisplayMode(isOwn ? .inline : .inlineLarge)
            .toolbar {
                if isOwn {
                    ToolbarItem(placement: .principal) {
                        title.font(.headline).lineLimit(1).opacity(isScrolled ? 1 : 0).accessibilityHidden(!isScrolled).accessibilityAddTraits(.isHeader)
                    }
                }
            }
    }

    private func large(_ top: CGFloat) -> some View {
        GeometryReader { page in
            title
                .font(.largeTitle.bold())
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                .accessibilityAddTraits(.isHeader)
                .accessibilityHidden(isScrolled || isSearching)
                .frame(width: max(80, page.size.width - 40 - CGFloat(buttons) * 48), height: BarProbe.height, alignment: .leading)
                .padding(.leading, 20)
                .offset(y: top - page.frame(in: .global).minY)
                .opacity(isScrolled || isSearching ? 0 : 1)
                .animation(.smooth(duration: 0.2), value: isSearching)
        }
        .allowsHitTesting(false)
    }
}

/// 导航栏在屏幕上从哪里开始。带搜索框的页面内容从更下面开始，不能拿它来推算
private struct BarProbe: UIViewRepresentable {
    static let height: CGFloat = 44
    let found: (CGFloat) -> Void

    func makeUIView(context: Context) -> Probe { Probe() }
    func updateUIView(_ view: Probe, context: Context) {
        view.found = found
        view.look()
    }

    final class Probe: UIView {
        var found: ((CGFloat) -> Void)?
        private var last: CGFloat?

        override func didMoveToWindow() {
            super.didMoveToWindow()
            look()
        }

        override func layoutSubviews() {
            super.layoutSubviews()
            look()
        }

        func look() {
            guard window != nil else { return }
            var next = next
            while let current = next, !(current is UINavigationController) { next = current.next }
            guard let bar = (next as? UINavigationController)?.navigationBar else { return }
            let top = bar.convert(bar.bounds, to: nil).minY
            guard top != last else { return }
            last = top
            // 排版途中不能改状态
            DispatchQueue.main.async { [found] in found?(top) }
        }
    }
}
