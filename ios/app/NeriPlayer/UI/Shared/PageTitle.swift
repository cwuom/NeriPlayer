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
    /// 一个按钮连同两边的空隙。导航栏的按钮跟着字号变大，到最大一档普通字号为止
    @ScaledMetric(relativeTo: .body) private var buttonRoom = 48.0

    /// 竖着拿的手机
    private var isUpright: Bool { !hasSideBars && sizeClass == .compact && UIDevice.current.userInterfaceIdiom == .phone }
    private var isOwn: Bool { isWanted && isUpright }

    func body(content: Content) -> some View {
        content
            .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top > 10 } action: { _, scrolled in
                withAnimation(.smooth(duration: 0.2)) { isScrolled = scrolled }
            }
            .onGeometryChange(for: Bool.self) { $0.safeAreaInsets.leading + $0.safeAreaInsets.trailing > 0 } action: { hasSideBars = $0 }
            .background { BarProbe(room: isUpright ? 8 : 0) { barTop = $0 }.accessibilityHidden(true) }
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
                .font(.title.bold())
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                .accessibilityAddTraits(.isHeader)
                .accessibilityHidden(isScrolled || isSearching)
                .frame(width: max(80, page.size.width - 40 - CGFloat(buttons) * min(buttonRoom, 66)), height: BarProbe.height, alignment: .leading)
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
    /// 导航栏上面多留一点，标题和按钮不贴着状态栏。SwiftUI 的 `safeAreaPadding` 挪不动导航栏
    let room: CGFloat
    let found: (CGFloat) -> Void

    func makeUIView(context: Context) -> Probe { Probe() }
    func updateUIView(_ view: Probe, context: Context) {
        view.found = found
        view.room = room
        view.look()
    }

    final class Probe: UIView {
        var found: ((CGFloat) -> Void)?
        var room: CGFloat = 0
        private var last: CGFloat?

        override func didMoveToWindow() {
            super.didMoveToWindow()
            look()
        }

        override func layoutSubviews() {
            super.layoutSubviews()
            look()
        }

        override func safeAreaInsetsDidChange() {
            super.safeAreaInsetsDidChange()
            look()
        }

        func look() {
            guard window != nil, found != nil else { return }
            var next = next
            while let current = next, !(current is UINavigationController) { next = current.next }
            guard let stack = next as? UINavigationController else { return }
            if stack.additionalSafeAreaInsets.top != room {
                stack.additionalSafeAreaInsets.top = room
                // 导航栏排好版才挪过去，那以后再量一次
                DispatchQueue.main.async { [weak self] in self?.look() }
            }
            let bar = stack.navigationBar, top = bar.convert(bar.bounds, to: nil).minY
            guard top != last else { return }
            last = top
            // 排版途中不能改状态
            DispatchQueue.main.async { [found] in found?(top) }
        }
    }
}
