import SwiftUI
import UIKit

/// 提示单独放在最上面一层，面板、播放页和欢迎页盖着时也看得见
final class ToastLayer {
    private var window: ToastWindow?

    func raise(for app: AppModel) {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        guard let scene = scenes.first(where: { $0.activationState == .foregroundActive }) ?? scenes.first, let main = scene.keyWindow?.rootViewController else { return }
        let window = window.flatMap { $0.windowScene === scene ? $0 : nil } ?? ToastWindow(scene: scene, app: app)
        self.window = window
        var top = main
        while let next = top.presentedViewController, !next.isBeingDismissed { top = next }
        // 只占顶上一截：铺满全屏的话，状态栏的黑白会跟着这一层走
        window.frame = CGRect(x: 0, y: 0, width: scene.coordinateSpace.bounds.width, height: 220)
        window.overrideUserInterfaceStyle = top.traitCollection.userInterfaceStyle
        window.traitOverrides.preferredContentSizeCategory = top.traitCollection.preferredContentSizeCategory
        // 面板和播放页的标题栏、平板顶上的标签栏都要让开
        let hasTopTabs = main.traitCollection.horizontalSizeClass == .regular && UIDevice.current.userInterfaceIdiom == .pad
        window.place.top = top !== main ? 52 : hasTopTabs ? 58 : 6
        window.isHidden = false
        window.layoutIfNeeded()
    }

    func lower() { window?.isHidden = true }
}

@Observable
private final class ToastPlace {
    var top: CGFloat = 6
    @ObservationIgnored var frame = CGRect.zero
}

private final class ToastWindow: UIWindow {
    let place = ToastPlace()

    init(scene: UIWindowScene, app: AppModel) {
        super.init(windowScene: scene)
        windowLevel = .normal + 1
        backgroundColor = .clear
        let host = UIHostingController(rootView: ToastHost(app: app, place: place))
        host.view.backgroundColor = .clear
        rootViewController = host
    }

    required init?(coder: NSCoder) { nil }

    override var canBecomeKey: Bool { false }

    /// 提示以外的地方照常点到下面
    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? { place.frame.contains(point) ? super.hitTest(point, with: event) : nil }
}

private struct ToastHost: View {
    let app: AppModel
    let place: ToastPlace

    var body: some View {
        ZStack(alignment: .top) {
            if let toast = app.toast {
                ToastView(toast: toast)
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { place.frame = $0 }
                    .onDisappear { if app.toast == nil { place.frame = .zero } }
                    .padding(.top, place.top)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .tint(Router.shared.showsPlayer ? .white : app.settings.accentColor)
    }
}
