import NeriCore
import SwiftUI

/// 首页：大卡片是现在最可能想听的，往下是自己的内容，再往下是各平台的推荐
struct HomeView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var scenePhase
    @State private var model = HomeModel()
    @State private var mine = Mine()
    @State private var refreshes = 0
    @State private var greeting = Greeting.now
    @Namespace private var zoom

    /// 从本机读出来的那部分
    struct Mine {
        var recent: [Song] = []
        var opened: [RecentCollection] = []
        var favorites: LocalPlaylist?
        var frequent: [ListenedSong] = []
        var artists: [ListenedGroup] = []
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 32) {
                HeroRow(mine: mine, model: model)
                ForEach(app.settings.home.visible(isInternational: app.settings.content.isInternational).filter(isAvailable)) { block in
                    switch block {
                    case .opened: ContinueShelf(items: mine.opened)
                    case .recent: RecentGrid(songs: mine.recent)
                    case .roaming: RoamingCard()
                    case .artists: FrequentArtists(artists: mine.artists)
                    case .shelf(let id): ShelfSection(id: id, model: model, token: token, zoom: zoom)
                    }
                }
            }
            .padding(.top, 4)
            .padding(.bottom, 28)
        }
        // 上面的内容后到时，停在顶部的页面不能被顶到中间去
        .defaultScrollAnchor(.top, for: .sizeChanges)
        .refreshable {
            refreshes += 1
            try? await Task.sleep(for: .milliseconds(600))
        }
        .navigationTitle(greeting.title)
        .toolbarTitleDisplayMode(.inlineLarge)
        .toolbar {
            if let ornament = app.mods.icon("home.title") { ToolbarItem { Image(uiImage: ornament).foregroundStyle(.tint).accessibilityHidden(true) }.plainBackground() }
            ToolbarItemGroup { ModBarButtons(bar: .home) }
            ToolbarItem { Button("刷新", systemImage: "arrow.clockwise") { refreshes += 1 }.haptic(.selection, trigger: refreshes) }
        }
        .task(id: app.libraryRevision) { await loadMine() }
        .onChange(of: app.mods.arranging.shelves, initial: true) { _, revision in model.arrange(revision, by: app.mods.core.lists) }
        // 顶上的大卡片要用到这两排，不等滚动到才加载
        .task(id: token) {
            async let charts: Void = model.load(.charts, token: token, from: app.core)
            async let lists: Void = model.load(.recommendedPlaylists, token: token, from: app.core)
            _ = await (charts, lists)
        }
        .onChange(of: scenePhase) { _, phase in if phase == .active { greeting = .now } }
        .navigationDestination(for: Route.self) { RouteView(route: $0, zoom: zoom) }
    }

    /// 下拉刷新、登录和增减服务器都要重新取
    private var token: String { "\(refreshes)-\(app.accounts.netease?.userId ?? "")-\(app.accounts.youtube?.userId ?? "")-\(app.accounts.servers.count)-\(app.settings.content.feedKey)" }

    /// 没有内容或者没登录的不占地方
    private func isAvailable(_ block: HomeBlock) -> Bool {
        switch block {
        case .opened: !mine.opened.isEmpty
        case .recent: !mine.recent.isEmpty
        case .roaming: true
        case .artists: mine.artists.count >= 3
        case .shelf(let id): id.isAvailable(app.accounts) && (id != .youtubePicks || app.settings.content.usesYouTube)
        }
    }

    private func loadMine() async {
        async let recent = app.core.recentlyPlayed(limit: 8)
        async let opened = app.core.recentCollections(limit: 12)
        async let playlists = app.core.playlists()
        async let report = app.core.listening(range: .recent(30), order: .time, limit: 30)
        let lists = (try? await playlists) ?? []
        let heard = try? await report
        let next = Mine(
            recent: ((try? await recent) ?? []).map(\.song),
            opened: (try? await opened) ?? [],
            favorites: lists.first { $0.isFavorites },
            frequent: heard?.songs ?? [],
            artists: heard?.artists ?? []
        )
        guard !Task.isCancelled else { return }
        withAnimation(Motion.gentle) { mine = next }
    }
}

private enum Greeting {
    case morning, afternoon, evening, night

    static var now: Greeting {
        switch Calendar.current.component(.hour, from: .now) {
        case 5..<12: .morning
        case 12..<18: .afternoon
        case 18..<23: .evening
        default: .night
        }
    }

    var title: LocalizedStringKey {
        switch self {
        case .morning: "早上好"
        case .afternoon: "下午好"
        case .evening: "晚上好"
        case .night: "夜深了"
        }
    }
}

/// 最近播放的两列小卡片，点一下接着听
private struct RecentGrid: View {
    let songs: [Song]
    @Environment(AppModel.self) private var app

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionTitle("最近播放") { NavigationLink(value: Route.history) { Text("全部") } }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 160), spacing: 10)], spacing: 10) {
                ForEach(songs, id: \.key) { song in
                    Button { app.player.play([song] + songs.filter { $0.key != song.key }) } label: {
                        HStack(spacing: 10) {
                            CoverImage(reference: song.coverUrl, size: 50, cornerRadius: 0)
                            Text(song.title).font(.footnote.weight(.semibold)).lineLimit(2).multilineTextAlignment(.leading)
                            Spacer(minLength: 0)
                            if app.player.isCurrent(song) { PlayingBars(isActive: app.player.isAdvancing, color: app.accentColor).padding(.trailing, 10) }
                        }
                        .background(.fill.quaternary)
                        .clipShape(.rect(cornerRadius: 10, style: .continuous))
                    }
                    .buttonStyle(.pressable(0.96))
                    .contextMenu { SongMenu(song: song) }
                }
            }
            .padding(.horizontal, 20)
        }
    }
}

/// 最近打开过的歌单、专辑和歌手，本地的和平台的排在一起
private struct ContinueShelf: View {
    let items: [RecentCollection]
    @Environment(AppModel.self) private var app

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionTitle("继续播放")
            Rail(spacing: 14) {
                ForEach(items, id: \.self) { item in
                    let local = app.playlists.first { $0.id == item.playlistId }
                    let isArtist = item.ref?.kind == .artist
                    NavigationLink(value: route(item)) {
                        VStack(alignment: isArtist ? .center : .leading, spacing: 8) {
                            MosaicCover(
                                covers: local?.covers ?? [item.coverUrl].compactMap { $0 }, size: 118, cornerRadius: isArtist ? 59 : 12,
                                symbol: local?.symbol ?? item.ref?.symbol ?? "music.note.list"
                            )
                            VStack(alignment: isArtist ? .center : .leading, spacing: 2) {
                                Text(local?.displayName ?? item.title).font(.footnote.weight(.medium))
                                Text(item.ref?.platform.displayName ?? "本地歌单").font(.caption).foregroundStyle(.secondary)
                            }
                            .lineLimit(1)
                        }
                        .frame(width: 118, alignment: isArtist ? .center : .leading)
                    }
                    .buttonStyle(.pressable(0.95))
                    .contextMenu {
                        if let ref = item.ref { CollectionMenu(collection: ref) }
                        Button("从这里移除", systemImage: "minus.circle") { app.perform { try await app.core.forgetRecent(item: item) } }
                    }
                }
            }
        }
    }

    private func route(_ item: RecentCollection) -> Route {
        if let ref = item.ref { return .collection(ref) }
        let local = app.playlists.first { $0.id == item.playlistId }
        return local?.isLocalFiles == true ? .localSongs : .playlist(id: item.playlistId, name: local?.displayName ?? item.title)
    }
}

/// 最近一个月听得多的歌手，点开是资料库和听歌记录里这位歌手的歌
private struct FrequentArtists: View {
    let artists: [ListenedGroup]
    @Environment(AppModel.self) private var app

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionTitle("你常听的歌手") { NavigationLink(value: Route.listening) { Text("听歌统计") } }
            Rail(spacing: 16) {
                ForEach(artists.prefix(12), id: \.name) { artist in
                    NavigationLink(value: Route.group(kind: .artist, name: artist.name, artist: "", includesHeard: true)) {
                        VStack(spacing: 8) {
                            CoverImage(reference: artist.coverUrl, size: 96, cornerRadius: 48, symbol: "music.microphone")
                            Text(artist.name).font(.footnote.weight(.medium)).lineLimit(1)
                        }
                        .frame(width: 96)
                    }
                    .buttonStyle(.pressable(0.95))
                }
            }
        }
    }
}

/// 一排推荐。滚到附近才开始加载
private struct ShelfSection: View {
    let id: ShelfId
    let model: HomeModel
    let token: String
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @State private var attempt = 0

    var body: some View {
        let title = Text(id.title)
        Group {
            switch model.state(id) {
            case .loading:
                VStack(alignment: .leading, spacing: 12) {
                    SectionTitle(title)
                    ShelfPlaceholder(showsCards: id.look != .songs)
                }
            case .ready(let shelf) where shelf.songs.isEmpty && shelf.collections.isEmpty:
                EmptyView()
            case .ready(let shelf):
                VStack(alignment: .leading, spacing: 12) {
                    SectionTitle(title) {
                        if id.look == .songs {
                            NavigationLink(value: Route.shelf(id)) { Text("全部") }
                        } else if id == .recommendedPlaylists {
                            NavigationLink(value: Route.categories) { Text("按分类找") }
                        } else if id == .youtubePicks {
                            NavigationLink(value: Route.youtubeHome) { Text("全部") }
                        }
                    }
                    content(shelf)
                }
                .transition(.opacity)
            case .failed(let kind):
                VStack(alignment: .leading, spacing: 10) {
                    SectionTitle(title)
                    HStack {
                        Label(String(localized: kind.text), systemImage: kind.symbol).font(.subheadline).foregroundStyle(.secondary)
                        Spacer()
                        Button("重试") { attempt += 1 }.font(.subheadline.weight(.semibold))
                    }
                    .padding(.horizontal, 20)
                }
            }
        }
        .task(id: "\(token)-\(attempt)") { await model.load(id, token: attempt == 0 ? token : "\(token)-\(attempt)", from: app.core) }
    }

    @ViewBuilder
    private func content(_ shelf: Shelf) -> some View {
        switch id.look {
        case .songs:
            SongPages(songs: shelf.songs)
        case .charts:
            Rail(spacing: 14) { ForEach(shelf.collections, id: \.key) { ChartCard(chart: $0, zoom: zoom) } }
        case .artists, .cards:
            Rail(spacing: 14) {
                ForEach(shelf.collections, id: \.key) { CollectionCard(collection: $0, size: id.look == .artists ? 104 : 148, zoom: zoom) }
            }
        }
    }
}

/// 榜单卡片：左边封面，右边前三名
private struct ChartCard: View {
    let chart: CollectionRef
    let zoom: Namespace.ID

    var body: some View {
        if chart.highlights.isEmpty {
            CollectionCard(collection: chart, size: 118, zoom: zoom)
        } else {
            NavigationLink(value: Route.collection(chart)) {
                HStack(spacing: 14) {
                    CoverImage(reference: chart.coverUrl, size: 94, cornerRadius: 10, symbol: "chart.bar.fill")
                        .matchedTransitionSource(id: chart.key, in: zoom) { $0.clipShape(.rect(cornerRadius: 10, style: .continuous)) }
                    VStack(alignment: .leading, spacing: 6) {
                        Text(chart.title).font(.subheadline.weight(.bold))
                        ForEach(Array(chart.highlights.prefix(3).enumerated()), id: \.offset) { index, line in
                            HStack(alignment: .firstTextBaseline, spacing: 7) {
                                Text(index + 1, format: .number).font(.caption.weight(.bold).monospacedDigit()).foregroundStyle(.tint)
                                Text(line).font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                    .lineLimit(1)
                    Spacer(minLength: 0)
                }
                .padding(12)
                .frame(width: 300, height: 118)
                .background(.fill.quaternary, in: .rect(cornerRadius: 16, style: .continuous))
                .contentShape(.rect)
            }
            .buttonStyle(.pressable(0.97))
        }
    }
}
