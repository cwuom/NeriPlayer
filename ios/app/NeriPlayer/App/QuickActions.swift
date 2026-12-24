import UIKit

/// 长按桌面图标出来的快捷操作
enum QuickAction: String, CaseIterable {
    case resume, favorites, search, history

    static func install() {
        UIApplication.shared.shortcutItems = allCases.map { action in
            UIApplicationShortcutItem(type: action.rawValue, localizedTitle: String(localized: action.title), localizedSubtitle: nil, icon: UIApplicationShortcutIcon(systemImageName: action.symbol))
        }
    }

    private var title: LocalizedStringResource {
        switch self {
        case .resume: "继续播放"
        case .favorites: "随机播放喜欢的音乐"
        case .search: "搜索"
        case .history: "播放历史"
        }
    }

    private var symbol: String {
        switch self {
        case .resume: "play.fill"
        case .favorites: "heart.fill"
        case .search: "magnifyingglass"
        case .history: "clock.arrow.circlepath"
        }
    }

    func run(app: AppModel, router: Router) {
        switch self {
        case .resume: Task { await app.run(.play) }
        case .favorites: Task { await app.run(.shuffleFavorites) }
        case .search: DeepLink.handle(DeepLink.page("explore"), app: app, router: router)
        case .history: DeepLink.handle(DeepLink.page("history"), app: app, router: router)
        }
    }
}

/// SwiftUI 不管快捷操作，只能从场景代理里接
final class SceneDelegate: NSObject, UIWindowSceneDelegate {
    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options: UIScene.ConnectionOptions) {
        LaunchGuard.appeared()
        if let item = options.shortcutItem { Self.run(item) }
    }

    func windowScene(_ windowScene: UIWindowScene, performActionFor item: UIApplicationShortcutItem) async -> Bool { Self.run(item) }

    @discardableResult
    private static func run(_ item: UIApplicationShortcutItem) -> Bool {
        guard !LaunchGuard.isPaused, let action = QuickAction(rawValue: item.type) else { return false }
        action.run(app: .shared, router: .shared)
        return true
    }
}
