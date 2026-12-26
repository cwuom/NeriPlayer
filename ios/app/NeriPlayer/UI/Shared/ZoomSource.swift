import SwiftUI

/// 正在屏幕上、可以放大成一页的封面。
///
/// 没有对应封面时不能用放大动画：返回时找不到落点，动画可能停在半路，页面一直蒙着灰。
@MainActor
private enum ZoomSources {
    static var shown: [String: Int] = [:]
}

extension View {
    func zoomSource(_ key: String, in space: Namespace.ID, cornerRadius: CGFloat = 0) -> some View {
        modifier(ZoomSource(key: key, space: space, cornerRadius: cornerRadius))
    }

    func zooms(from key: String, in space: Namespace.ID) -> some View { modifier(ZoomPage(key: key, space: space)) }
}

private struct ZoomSource: ViewModifier {
    let key: String
    let space: Namespace.ID
    let cornerRadius: CGFloat
    @Environment(\.isMeasuring) private var isMeasuring

    func body(content: Content) -> some View {
        if isMeasuring {
            content
        } else {
            content
                .matchedTransitionSource(id: key, in: space) { $0.clipShape(.rect(cornerRadius: cornerRadius, style: .continuous)) }
                .onAppear { ZoomSources.shown[key, default: 0] += 1 }
                .onDisappear { ZoomSources.shown[key] = ZoomSources.shown[key].flatMap { $0 > 1 ? $0 - 1 : nil } }
        }
    }
}

private struct ZoomPage: ViewModifier {
    let key: String
    let space: Namespace.ID
    /// 打开时定下来，不能中途换
    @State private var hasSource: Bool

    init(key: String, space: Namespace.ID) {
        self.key = key
        self.space = space
        _hasSource = State(initialValue: ZoomSources.shown[key] != nil)
    }

    func body(content: Content) -> some View {
        if hasSource { content.navigationTransition(.zoom(sourceID: key, in: space)) } else { content }
    }
}
