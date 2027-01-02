import SwiftUI

@main
struct NeriPlayerApp: App {
    @UIApplicationDelegateAdaptor private var delegate: AppDelegate
    @State private var isSafeMode = LaunchGuard.isSafeMode
    @Environment(\.scenePhase) private var scenePhase

    init() {
        AppLog.surviveCoreErrors()
        LaunchGuard.begin()
        if !LaunchGuard.isSafeMode { Router.shared.tab = AppModel.shared.settings.look.startPage.tab }
    }

    var body: some Scene {
        WindowGroup {
            // 安全模式下连根状态都不建，问题多半就出在那里
            if isSafeMode { SafeModeView { isSafeMode = false } } else { MainView() }
        }
        // iPad 接键盘时的快捷键，按住 ⌘ 能看到全部
        .commands {
            if !isSafeMode { PlayerCommands() }
        }
        .onChange(of: scenePhase) { old, phase in
            guard !isSafeMode else { return }
            // 用着用着离开前台，说明这次打开没有问题
            if old == .active { LaunchGuard.settled() }
            AppModel.shared.sceneChanged(phase)
        }
    }
}

private struct MainView: View {
    @State private var app = AppModel.shared
    @State private var router = Router.shared

    var body: some View {
        RootView()
            .environment(app)
            .environment(router)
            .tint(app.accentColor)
            .environment(\.onAccent, app.settings.accent.onColor)
            // 换歌时颜色慢慢过渡过去
            .animation(.smooth(duration: 0.6), value: app.player.backdrop)
            .transformEnvironment(\.locale) { [changes = app.mods.textChanges] locale in
                // 地区还是那个地区，只是写法变了，界面上的文字会因此重新查一遍，正在看的页面不会被打断
                if changes > 0 { locale = ReplacedTexts.marked(locale, changes) }
            }
            .background { ThemeWatch() }
            .onChange(of: app.settings.look.textSize, initial: true) { _, size in size.apply() }
            .onChange(of: app.settings.appearance, initial: true) { _, appearance in appearance.apply() }
            .task {
                await app.start()
                try? await Task.sleep(for: .seconds(5))
                LaunchGuard.settled()
            }
            .onOpenURL { url in DeepLink.handle(url, app: app, router: router) }
    }
}

/// 模组想知道界面是深色还是浅色
private struct ThemeWatch: View {
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        Color.clear.onChange(of: scheme, initial: true) { AppModel.shared.core.mods.device.themeChanged(isDark: scheme == .dark) }
    }
}

private struct PlayerCommands: Commands {
    var body: some Commands {
        CommandMenu("播放控制") {
            let player = AppModel.shared.player, router = Router.shared
            Button(player.isPlaying ? "暂停" : "播放") { player.togglePlay() }.keyboardShortcut(.space, modifiers: []).disabled(!player.hasSong)
            Button("下一首") { player.next() }.keyboardShortcut(.rightArrow).disabled(!player.hasSong)
            Button("上一首") { player.previous() }.keyboardShortcut(.leftArrow).disabled(!player.hasSong)
            Button("打开播放页") { router.showsPlayer = true }.keyboardShortcut("l").disabled(!player.hasSong)
            Divider()
            Button("搜索") { router.tab = .explore }.keyboardShortcut("f")
        }
    }
}

private extension AppModel {
    func sceneChanged(_ phase: ScenePhase) {
        together.sceneChanged(phase)
        lan.sceneChanged(phase)
        vocals.sceneChanged(phase)
        // 随时可能被系统结束，进后台先把进度存好
        if phase == .background {
            saveBeforeSuspension()
            saveTraffic()
            wasInBackground = true
            InsightSchedule.plan(settings)
        }
        mods.core.visibilityChanged(isShown: phase != .background)
        if phase == .active {
            surfaces?.refreshWidgets()
            mods.showHalted()
            askAboutPublicRepository(isSeen: true)
            // 只是拉了一下控制中心的话端口还在，重开会打断正在问的工具
            if wasInBackground {
                Task { await dataServer.resume() }
                mods.reopenPorts()
            }
            surfaces?.updateActivity()
            if isReady {
                core.sync.syncIfStale()
                servers.refreshLikes()
                // 也许在别处腾出了空间
                downloads.startNext()
            }
            checkFiles()
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        LaunchGuard.built()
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
        guard !LaunchGuard.isPaused else { return }
        AppModel.shared.surfaces?.endActivityBeforeExit()
    }

    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String, completionHandler: @escaping () -> Void) {
        // 停在安全模式时先不收，系统下次打开时会再交过来
        guard !LaunchGuard.isPaused else { return completionHandler() }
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
