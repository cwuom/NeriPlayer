import NeriCore
import SwiftUI

/// 首页。用户把它交给了模组时换成那一页，应用自己的不载入，也不联网
struct HomeView: View {
    @Environment(AppModel.self) private var app
    @Namespace private var zoom

    var body: some View {
        Group {
            if app.mods.awaitsHome {
                Color.clear
            } else if let owner = app.mods.homeTurn?.owner, let page = owner.page {
                ModHomePage(owner: owner, link: page).id(page.id)
            } else {
                // 换了账号就从头来，上一个人的推荐不能留在页面上，更不能点了就放。服务器的歌只取排在最前的那一台
                OwnHome(zoom: zoom).id("\(app.accounts.netease?.userId ?? "")-\(app.accounts.youtube?.userId ?? "")-\(app.accounts.servers.first?.id ?? "")")
            }
        }
        .navigationDestination(for: Route.self) { RouteView(route: $0, zoom: zoom) }
    }
}

/// 上面是自己听过的和今天的推荐，往下是各平台的内容。先后和安卓一样，用户可以自己排
struct OwnHome: View {
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @State private var model = HomeModel()
    /// 还没读出来时是空的
    @State private var kept: Mine?
    /// `kept` 是曲库哪一版时读的。切到别的标签再回来，没有变过就不用再读
    @State private var keptAt: Reading?
    @State private var reads = ReadOrder<Mine>()
    @State private var refreshes = 0
    @State private var width: CGFloat = 0
    /// 推荐到了第几批，早上六点以后要重新取
    @State private var batch = Date.now.recommendationBatch
    @Environment(\.scenePhase) private var scenePhase

    /// 从本机读出来的那部分
    struct Mine: Equatable {
        var recent: [Song] = []
        var opened: [RecentCollection] = []
        var favorites: LocalPlaylist?
        var artists: [ListenedGroup] = []
    }

    /// 关掉 YouTube 以后不列它的内容，点了也打不开，封面更不用去取
    private var mine: Mine {
        var shown = kept ?? Mine()
        if !app.settings.content.usesYouTube {
            shown.recent.removeAll { $0.platform == .youtube }
            shown.opened.removeAll { $0.ref?.platform == .youtube }
        }
        return shown
    }

    var body: some View {
        let rows = HomeRow.rows(blocks.filter(isAvailable), isWide: width >= 700)
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 30) {
                HomeGreeting().padding(.horizontal, 20).padding(.top, 4).padding(.bottom, -6)
                ModCards(bar: .home, spacing: 30)
                // 自己听过的排在最上面。等它读出来再一起摆，不然先摆好的会被往下推
                if kept != nil {
                    ForEach(rows) { row in
                        if let beside = row.beside {
                            HStack(spacing: 14) { block(row.first).pageInset(0); block(beside).pageInset(0) }.padding(.horizontal, 20).environment(\.homeCardHeight, 188)
                        } else {
                            // 两张大卡片挨着，别的栏目隔开一些
                            block(row.first).padding(.bottom, row.isCloseToNext ? -16 : 0)
                        }
                    }
                    NavigationLink(value: Route.setting(.home)) {
                        Label("首页内容", systemImage: "slider.horizontal.3").font(.subheadline.weight(.medium)).foregroundStyle(.secondary).padding(.horizontal, 18).padding(.vertical, 10).background(.fill.quaternary, in: .capsule)
                    }
                    .buttonStyle(.pressable(0.95))
                    .frame(maxWidth: .infinity)
                }
            }
            .padding(.bottom, 28)
            .animation(kept == nil ? nil : Motion.gentle, value: rows)
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        // 上面的内容后到时，停在顶部的页面不能被顶到中间去
        .defaultScrollAnchor(.top, for: .sizeChanges)
        .buildsRowMenusAtRest()
        .refreshable {
            refreshes += 1
            try? await Task.sleep(for: .milliseconds(600))
        }
        .pageTitle(Text(HomeTitle.current), buttons: 1 + (app.mods.icon("home.title") == nil ? 0 : 1) + min(2, app.mods.bars[.home]?.count ?? 0))
        .toolbar {
            if let ornament = app.mods.icon("home.title") { ToolbarItem { Image(uiImage: ornament).foregroundStyle(.tint).accessibilityHidden(true) }.plainBackground() }
            ToolbarItemGroup { ModBarButtons(bar: .home) }
            ToolbarItem { Button("刷新", systemImage: "arrow.clockwise") { refreshes += 1 }.haptic(.selection, trigger: refreshes) }
        }
        .task(id: "\(app.activityRevision)-\(refreshes)") { await loadMine() }
        .task {
            // 本机的内容迟迟读不出来时，页面也不能一直空着
            guard (try? await Task.sleep(for: .milliseconds(400))) != nil, kept == nil else { return }
            show(Mine())
        }
        .task(id: shelvesToken) { try? await app.mods.core.sources.refreshHome(isForced: refreshes > 0) }
        .onChange(of: app.mods.homeTurn?.owner, initial: true) { _, owner in check(owner) }
        .onChange(of: app.mods.arranging.shelves, initial: true) { _, revision in model.arrange(revision, by: app.mods.core.lists) }
        // 上次没取到的几排合成了一条，自己不在屏幕上，由这里一起重来
        .task(id: token) { retry() }
        .task(id: scenePhase) {
            // 断网时没换成的，回到应用时再试一次
            if scenePhase == .active { retry() }
            // 锁着屏听了半天，回来时常听的歌手可能换了先后。刚打开时上面那个会读，不用读两遍
            if scenePhase == .active, kept != nil { await loadMine() }
            while scenePhase == .active, !Task.isCancelled {
                batch = Date.now.recommendationBatch
                try? await Task.sleep(for: .seconds(Date.now.untilNextRecommendations))
            }
        }
    }

    private func retry() {
        let shown: [ShelfId] = blocks.compactMap { if case .shelf(let id) = $0, isOpen(id) { id } else { nil } }
        model.retry(shown, token: token, from: app.core)
        model.check(shown, token: token, from: app.core)
    }

    @ViewBuilder
    private func block(_ block: HomeBlock) -> some View {
        switch block {
        case .opened: RecordShelf(items: mine.opened, favorites: mine.favorites, isWide: width >= 700)
        case .recent: RecentRail(songs: mine.recent)
        case .roaming: RoamingCard().modifier(InsetCard())
        case .artists: FrequentArtists(artists: mine.artists)
        case .shelf(.dailySongs):
            Group {
                if app.accounts.netease == nil {
                    let popular = model.state(.recommendedPlaylists)
                    SignInCard(covers: popular.value?.collections.prefix(3).compactMap(\.coverUrl) ?? [], isWaiting: popular.isLoading)
                } else {
                    DailyCard(state: model.state(.dailySongs), retry: retry)
                }
            }
            .modifier(InsetCard())
            // 没登录时借推荐歌单的封面
            .task(id: token) { await model.load(app.accounts.netease == nil ? .recommendedPlaylists : .dailySongs, token: token, from: app.core) }
        case .shelf(let id): ShelfSection(id: id, model: model, token: token, zoom: zoom, retry: retry)
        case .added(let id, _):
            if let shelf = app.mods.homeShelves.first(where: { $0.key == id }) { DetailShelf(section: shelf.section, fillsPage: false, zoom: zoom).padding(.vertical, -10) }
        }
    }

    /// 模组想把开着的全藏起来时不听它的，原因写进它的日志
    private func check(_ owner: ModHomeClaim?) {
        if let owner { app.mods.core.homes.check(claim: owner, visible: own.map(\.id)) }
    }

    /// 刷新，或者音源换了账号时重新取它们的那几排
    private var shelvesToken: String { "\(refreshes)-\(app.mods.sources.map(\.accountKey))" }

    /// 用户开着的，按用户排的先后
    private var own: [HomeBlock] { app.settings.home.visible(isInternational: app.settings.content.isInternational, added: app.mods.homeBlocks) }

    /// 有模组来排时听它的
    private var blocks: [HomeBlock] {
        let own = own
        guard let owner = app.mods.homeTurn?.owner else { return own }
        return owner.arrange(visible: own.map(\.id)).compactMap { id in own.first { $0.id == id } }
    }

    /// 下拉刷新、登录、增减服务器和换了一批推荐都要重新取
    private var token: String { "\(refreshes)-\(batch)-\(app.accounts.netease?.userId ?? "")-\(app.accounts.youtube?.userId ?? "")-\(app.accounts.servers.map(\.id))-\(app.settings.content.feedKey)" }

    /// 没有内容或者没登录的不占地方
    private func isAvailable(_ block: HomeBlock) -> Bool {
        switch block {
        case .opened: !mine.opened.isEmpty || (mine.favorites?.songCount ?? 0) > 0
        case .recent: !mine.recent.isEmpty
        case .roaming: true
        case .artists: mine.artists.count >= 3
        case .added: true
        // 没登录时这里是登录的入口
        case .shelf(.dailySongs): true
        case .shelf(let id) where model.isBlank(id): false
        // 没取到的几排合成一条提示，放在第一个没取到的位置上
        case .shelf(let id) where model.failure(id) != nil: id == firstFailed
        case .shelf(let id): isOpen(id)
        }
    }

    /// 登录了、也没有关掉的平台
    private func isOpen(_ id: ShelfId) -> Bool { id.isAvailable(app.accounts) && (id != .youtubePicks || app.settings.content.usesYouTube) }

    private var firstFailed: ShelfId? {
        blocks.lazy.compactMap { if case .shelf(let id) = $0, id != .dailySongs, isOpen(id), !model.isBlank(id) { id } else { nil } }.first { model.failure($0) != nil }
    }

    /// 过了零点，“最近 30 天”也换了一段
    private struct Reading: Equatable { let revision, listened: Int64; let refreshes: Int; let day: Date }

    private func loadMine() async {
        let reading = Reading(revision: app.activityRevision, listened: app.core.listenedVersion, refreshes: refreshes, day: Calendar.current.startOfDay(for: .now))
        guard keptAt != reading else { return }
        let read = reads.start()
        async let recent = app.core.recentlyPlayed(limit: 12)
        async let opened = app.core.recentCollections(limit: 12)
        async let playlists = app.core.playlists()
        async let report = app.core.listening(range: .recent(30), order: .time, limit: 30)
        // 读不出来的留着上次的，下次回到首页再读一遍
        let songs = try? await recent, collections = try? await opened, lists = try? await playlists
        guard !Task.isCancelled else { return }
        var next = kept ?? Mine()
        reads.put(songs?.map(\.song), at: \.recent, of: &next, from: read)
        reads.put(collections, at: \.opened, of: &next, from: read)
        reads.put(lists.map { $0.first { $0.isFavorites } }, at: \.favorites, of: &next, from: read)
        show(next)
        // 常听的歌手要翻统计，慢一些，又排在下面，不让整页等它
        let heard = try? await report
        guard !Task.isCancelled else { return }
        // 等的这会儿别的那次可能已经换过上面几样
        next = kept ?? next
        reads.put(heard?.artists, at: \.artists, of: &next, from: read)
        show(next)
        if songs != nil, collections != nil, lists != nil, heard != nil, reads.isLatest(read) { keptAt = reading }
    }

    private func show(_ next: Mine) {
        guard next != kept else { return }
        withAnimation(kept == nil ? .easeOut(duration: 0.2) : Motion.gentle) { kept = next }
    }
}

/// 听歌和回到应用都会去读，同时有几次时先开始的可能后读完。每一样各记各的，比已经摆出来的还早就不要了
struct ReadOrder<Kept> {
    private var started = 0
    private var shown: [PartialKeyPath<Kept>: Int] = [:]

    mutating func start() -> Int {
        started += 1
        return started
    }

    /// 没读出来的传空。它不占位置，先开始的那次读出来了照样能用
    mutating func put<Value>(_ value: Value?, at place: WritableKeyPath<Kept, Value>, of kept: inout Kept, from read: Int) {
        guard let value, read >= shown[place, default: 0] else { return }
        shown[place] = read
        kept[keyPath: place] = value
    }

    func isLatest(_ read: Int) -> Bool { read == started }
}

/// 首页的一行。宽屏上每日推荐和私人漫游挨着时并排放
struct HomeRow: Identifiable, Equatable {
    let first: HomeBlock
    var beside: HomeBlock?
    /// 下一行也是大卡片
    var isCloseToNext = false
    var id: String { first.id }

    private static let cards: Set<HomeBlock> = [.shelf(.dailySongs), .roaming]

    static func rows(_ blocks: [HomeBlock], isWide: Bool) -> [HomeRow] {
        var rows: [HomeRow] = []
        for block in blocks {
            if let last = rows.last, last.beside == nil, cards.contains(last.first), cards.contains(block) {
                if isWide {
                    rows[rows.count - 1].beside = block
                    continue
                }
                rows[rows.count - 1].isCloseToNext = true
            }
            rows.append(HomeRow(first: block))
        }
        return rows
    }
}

private struct InsetCard: ViewModifier {
    @Environment(\.pageInset) private var inset
    func body(content: Content) -> some View { content.padding(.horizontal, inset) }
}

private extension View {
    func pageInset(_ inset: CGFloat) -> some View { environment(\.pageInset, inset) }
}
