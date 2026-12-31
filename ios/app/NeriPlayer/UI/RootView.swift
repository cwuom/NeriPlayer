import NeriCore
import SwiftUI

struct RootView: View {
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Namespace private var playerZoom

    /// 这里只读整个应用共用的几样。读了“现在是哪个标签”“播放页开着没有”的话，切标签、开播放页时四个页面都要跟着重算
    var body: some View {
        @Bindable var router = router
        VStack(spacing: 0) {
            // 标签页和导航栏由系统排版，不理会外面加的留白，要真的占掉一行才会往下让
            if app.isOffline, app.settings.hasConsented { OfflineNotice().transition(.move(edge: .top).combined(with: .opacity)) }
            Group {
                if let failure = app.startupFailure {
                    FailureView(kind: failure) { Task { await app.start() } }
                } else if app.settings.hasConsented {
                    MainTabs(zoom: playerZoom)
                } else {
                    // 同意使用说明之前不建首页，免得它先去各平台取内容
                    Color(.systemGroupedBackground).ignoresSafeArea()
                }
            }
        }
        .fullScreenCover(isPresented: $router.showsPlayer) {
            NowPlayingView()
                .navigationTransition(.zoom(sourceID: "player", in: playerZoom))
                .modifier(CommonSheets(isInPlayer: true))
        }
        .fullScreenCover(isPresented: .init(get: { app.isReady && !(app.settings.hasOnboarded && app.settings.hasConsented) }, set: { _ in })) { WelcomeView() }
        .modifier(CommonSheets(isInPlayer: false))
        .onChange(of: sizeClass) { _, size in
            if size == .compact { router.leaveSidebar(app.playlists) }
        }
        .onChange(of: app.playlists.map(\.id)) { _, ids in
            // 正看着的歌单被删掉，或者在别的设备上删了同步过来
            if case .playlist(let id) = router.tab, !ids.contains(id) { router.leaveSidebar(app.playlists) }
        }
    }
}

private struct MainTabs: View {
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @Environment(\.horizontalSizeClass) private var sizeClass

    private var hasTopTabs: Bool { sizeClass == .regular && UIDevice.current.userInterfaceIdiom == .pad }

    var body: some View {
        @Bindable var router = router
        TabView(selection: $router.tab) {
            Tab(value: AppTab.home) {
                NavigationStack(path: $router.homePath) { HomeView().pageBackdrop() }.modifier(LegacyMiniPlayer(zoom: zoom))
            } label: { TabLabel(title: "首页", symbol: "music.note.house", slot: "nav.home", tab: .home) }
            Tab(value: AppTab.explore) {
                NavigationStack(path: $router.explorePath) { SearchView().pageBackdrop() }.modifier(LegacyMiniPlayer(zoom: zoom))
            } label: { TabLabel(title: "探索", symbol: "magnifyingglass", slot: "nav.explore", tab: .explore) }
            Tab(value: AppTab.library) {
                NavigationStack(path: $router.libraryPath) { LibraryView().pageBackdrop() }.modifier(LegacyMiniPlayer(zoom: zoom))
            } label: { TabLabel(title: "媒体库", symbol: "square.stack", slot: "nav.library", tab: .library) }
            Tab(value: AppTab.settings) {
                NavigationStack(path: $router.settingsPath) { SettingsView().pageBackdrop() }.modifier(LegacyMiniPlayer(zoom: zoom))
            } label: { TabLabel(title: "设置", symbol: "gearshape", slot: "nav.settings", tab: .settings) }
            // 平板的侧栏里把本地歌单也列出来，一点就到。折叠屏没有侧栏，列了会多出一个“更多”页
            if hasTopTabs {
                TabSection("本地歌单") {
                    ForEach(app.playlists, id: \.id) { playlist in
                        Tab(playlist.displayName, systemImage: playlist.symbol, value: AppTab.playlist(playlist.id)) {
                            NavigationStack(path: $router.playlistPath) { SidebarPlaylist(playlist: playlist).pageBackdrop() }
                                .modifier(LegacyMiniPlayer(zoom: zoom))
                        }
                    }
                }
                // 顶上那一排不放，媒体库里已经有了
                .tabPlacement(.sidebarOnly)
            }
        }
        .tabViewStyle(.sidebarAdaptable)
        .modifier(PlaylistPathReset())
        .modifier(MiniPlayerAccessory(zoom: zoom))
    }
}

/// 换标签时，侧栏里那张歌单打开过的页面收回去
private struct PlaylistPathReset: ViewModifier {
    @Environment(Router.self) private var router

    func body(content: Content) -> some View { content.onChange(of: router.tab) { router.playlistPath = [] } }
}

/// 底部导航的图标，模组可以换成自己画的
private struct TabLabel: View {
    let title: LocalizedStringKey
    let symbol: String
    let slot: String
    let tab: AppTab
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router

    var body: some View {
        if let icon = app.mods.icon(slot, isSelected: router.tab == tab) { Label { Text(title) } icon: { Image(uiImage: icon) } } else { Label(title, systemImage: symbol) }
    }
}

/// 没网时顶上的一条，说清楚还能听什么，点一下就到。恢复以后自己收起
private struct OfflineNotice: View {
    @Environment(Router.self) private var router

    var body: some View {
        Button { router.open(.downloads) } label: {
            HStack(spacing: 6) {
                Image(systemName: "wifi.slash")
                Text("没有网络，下载过的歌还能听")
                Image(systemName: "chevron.right").font(.caption2.weight(.bold)).foregroundStyle(.tertiary)
            }
            .font(.footnote.weight(.medium))
            .foregroundStyle(.secondary)
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            .padding(.horizontal, 16)
            .frame(maxWidth: .infinity, minHeight: 36)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        // 连状态栏一起铺满，下面的页面有颜色时也看得出这是单独的一条
        .background(Color(.secondarySystemBackground), ignoresSafeAreaEdges: .top)
    }
}

private struct SidebarPlaylist: View {
    let playlist: LocalPlaylist
    @Namespace private var zoom

    var body: some View {
        Group {
            if playlist.isLocalFiles { LocalSongsPage() } else { PlaylistPage(id: playlist.id, name: playlist.displayName) }
        }
        .navigationDestination(for: Route.self) { RouteView(route: $0, zoom: zoom) }
    }
}

/// 添加到歌单和围绕一首歌的面板，两处都可能弹；播放页盖在上面时由播放页自己弹
private struct CommonSheets: ViewModifier {
    /// 播放页盖着的时候由播放页来弹，底下那份不动
    let isInPlayer: Bool
    @Environment(Router.self) private var router
    @Environment(AppModel.self) private var app

    private var isActive: Bool { isInPlayer || !router.showsPlayer && app.settings.hasOnboarded && app.settings.hasConsented }

    func body(content: Content) -> some View {
        content
            .sheet(item: .init(get: { isActive ? router.addingToPlaylist : nil }, set: { router.addingToPlaylist = $0 })) { AddToPlaylistSheet(songs: $0.songs, onAdded: $0.onAdded) }
            .sheet(item: .init(get: { isActive ? router.songSheet : nil }, set: { router.songSheet = $0 })) { SongSheet(request: $0) }
            .sheet(item: .init(get: { isActive ? router.signingIn : nil }, set: { router.signingIn = $0 })) { request in if let mod = app.mods.info(request.id) { ModSignInSheet(mod: mod) } }
            .sheet(isPresented: .init(get: { isActive && router.showsTogether }, set: { router.showsTogether = $0 })) { TogetherSheet() }
    }
}

/// iOS 26 起放进系统的标签栏附件，跟着标签栏一起收放
private struct MiniPlayerAccessory: ViewModifier {
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app

    func body(content: Content) -> some View {
        if #available(iOS 26.1, *) {
            content
                .tabBarMinimizeBehavior(.onScrollDown)
                .tabViewBottomAccessory(isEnabled: app.player.hasSong) { AccessoryMiniPlayer().matchedTransitionSource(id: "player", in: zoom) }
        } else if #available(iOS 26, *) {
            content
                .tabBarMinimizeBehavior(.onScrollDown)
                .tabViewBottomAccessory { AccessoryMiniPlayer().matchedTransitionSource(id: "player", in: zoom) }
        } else {
            content
        }
    }
}

/// 更早的系统没有标签栏附件，自己在标签栏上方放一条
private struct LegacyMiniPlayer: ViewModifier {
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app

    func body(content: Content) -> some View {
        if #available(iOS 26, *) {
            content
        } else {
            content.safeAreaInset(edge: .bottom) {
                if app.player.hasSong {
                    MiniPlayer()
                        .padding(.vertical, 6)
                        .background(.regularMaterial, in: .rect(cornerRadius: 16, style: .continuous))
                        .shadow(color: .black.opacity(0.14), radius: 14, y: 5)
                        .matchedTransitionSource(id: "player", in: zoom) { $0.clipShape(.rect(cornerRadius: 16, style: .continuous)) }
                        .frame(maxWidth: 560)
                        .padding(.horizontal, 10)
                        .padding(.bottom, 6)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .animation(Motion.cover, value: app.player.hasSong)
        }
    }
}
