import SwiftUI

@main
struct NeriPlayerApp: App {
    @UIApplicationDelegateAdaptor private var delegate: AppDelegate
    @State private var app = AppModel.shared
    @State private var router = Router.shared
    @Environment(\.scenePhase) private var scenePhase

    init() { Router.shared.tab = AppModel.shared.settings.look.startPage.tab }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(app)
                .environment(router)
                .tint(app.settings.accentColor)
                .environment(\.onAccent, app.settings.accent.onColor)
                .preferredColorScheme(app.settings.appearance.scheme)
                .task { await app.start() }
                .onOpenURL { url in DeepLink.handle(url, app: app, router: router) }
        }
        // iPad 接键盘时的快捷键，按住 ⌘ 能看到全部
        .commands {
            CommandMenu("播放控制") {
                let player = app.player
                Button(player.isPlaying ? "暂停" : "播放") { player.togglePlay() }.keyboardShortcut(.space, modifiers: []).disabled(!player.hasSong)
                Button("下一首") { player.next() }.keyboardShortcut(.rightArrow).disabled(!player.hasSong)
                Button("上一首") { player.previous() }.keyboardShortcut(.leftArrow).disabled(!player.hasSong)
                Button("打开播放页") { router.showsPlayer = true }.keyboardShortcut("l").disabled(!player.hasSong)
                Divider()
                Button("搜索") { router.tab = .explore }.keyboardShortcut("f")
            }
        }
        .onChange(of: scenePhase) { _, phase in
            app.together.sceneChanged(phase)
            app.vocals.sceneChanged(phase)
            // 随时可能被系统结束，进后台先把进度存好
            if phase == .background {
                app.core.player.persistNow()
                app.syncBeforeSuspension()
                app.saveTraffic()
                app.wasInBackground = true
                InsightSchedule.plan(app.settings.insight)
            }
            if phase == .active {
                app.surfaces?.refreshWidgets()
                app.surfaces?.updateActivity()
                if app.isReady {
                    app.core.sync.syncIfStale()
                    app.mods.core.refreshToday()
                }
                app.checkFiles()
            }
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        QuickAction.install()
        InsightSchedule.register()
        return true
    }

    func application(_ application: UIApplication, configurationForConnecting session: UISceneSession, options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        let configuration = UISceneConfiguration(name: nil, sessionRole: session.role)
        configuration.delegateClass = SceneDelegate.self
        return configuration
    }

    func applicationWillTerminate(_ application: UIApplication) {
        AppModel.shared.surfaces?.endActivityBeforeExit()
    }

    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String, completionHandler: @escaping () -> Void) {
        let app = AppModel.shared
        Task { await app.start() }
        Task {
            if identifier == ModelTransfer.identifier { await ModelTransfer.shared.drained() } else { await app.downloads.finishBackgroundEvents() }
            completionHandler()
        }
    }

    func applicationDidReceiveMemoryWarning(_ application: UIApplication) {
        Task { await ImagePipeline.shared.clearMemory() }
    }
}
