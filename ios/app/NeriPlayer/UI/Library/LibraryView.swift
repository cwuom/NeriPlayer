import NeriCore
import SwiftUI

/// 媒体库顶上的来源，左右滑动或点名字切换，每一页各自记住滚到哪里
enum LibrarySource: String, CaseIterable, Identifiable {
    case local, saved, roaming, netease, bilibili, youtube, server, mods

    var id: Self { self }

    var title: LocalizedStringKey {
        switch self {
        case .local: "本地"
        case .saved: "收藏"
        case .roaming: "漫游"
        case .netease: "网易云"
        case .bilibili: "哔哩哔哩"
        case .youtube: "YouTube"
        case .server: "我的音乐"
        case .mods: "模组"
        }
    }

    /// 存下来的顺序里还没有的新标签，接在默认顺序里它前面那个的后面，不全堆到末尾
    static func completed(_ stored: [LibrarySource]) -> [LibrarySource] {
        allCases.enumerated().reduce(into: stored) { list, item in
            guard !list.contains(item.element) else { return }
            let before = item.offset > 0 ? list.firstIndex(of: allCases[item.offset - 1]) : nil
            list.insert(item.element, at: before.map { $0 + 1 } ?? 0)
        }
    }
}

extension AppModel {
    /// 关了 YouTube、没有装带歌单的模组时，媒体库里也没有它们的标签
    var shownLibrarySources: [LibrarySource] {
        settings.librarySources.filter { $0 != .youtube || settings.content.usesYouTube }.filter { $0 != .mods || !mods.librarySources.isEmpty }
    }

    func title(of source: LibrarySource) -> Text { source == .mods ? Text(verbatim: mods.librarySources.tabTitle) : Text(source.title) }
}

struct LibraryView: View {
    @Environment(AppModel.self) private var app
    @State private var source = LibrarySource.local
    @State private var shown: LibrarySource?
    /// 多选按钮有多高，第一次量到之前先用一行的
    @State private var barHeight: CGFloat = 66
    @Namespace private var zoom

    var body: some View {
        // 在漫游页里多选自动歌单，选完之前不换到别的页
        let picked = source == .roaming ? app.localRoaming.picked : nil
        VStack(spacing: 0) {
            SourceBar(selection: $source).disabled(picked != nil).opacity(picked == nil ? 1 : 0.45)
            GeometryReader { proxy in
                let inset = proxy.safeAreaInsets
                ScrollView(.horizontal) {
                    LazyHStack(spacing: 0) {
                        ForEach(app.shownLibrarySources) { item in
                            ScrollView {
                                VStack(spacing: 0) {
                                    ModCards(bar: .library)
                                    page(item)
                                }
                                .padding(.bottom, 24).padding(.leading, inset.leading).padding(.trailing, inset.trailing) }
                                // 外面不让左右翻页时会一路传进来，这一页自己照常上下滚
                                .scrollDisabled(false)
                                .contentMargins(.bottom, inset.bottom + (picked == nil ? 0 : barHeight + 18), for: .automatic)
                                .scrollDismissesKeyboard(.immediately)
                                // 每一页铺满到屏幕边缘，两侧有状态栏或标签栏时不会露出下一页
                                .frame(width: proxy.size.width + inset.leading + inset.trailing)
                        }
                    }
                    .scrollTargetLayout()
                }
                .scrollTargetBehavior(.paging)
                .scrollDisabled(picked != nil)
                .scrollPosition(id: $shown)
                .scrollIndicators(.hidden)
                .ignoresSafeArea(edges: [.horizontal, .bottom])
                // 折叠屏开合、分屏改变宽度时留在原来那一页
                .onChange(of: proxy.size.width) { shown = nil; Task { shown = source } }
            }
        }
        .modifier(RoamingPicking(isShown: picked != nil, barHeight: $barHeight))
        .pageTitle(picked.map { Text("已选 \($0.count) 个") } ?? Text("媒体库"), buttons: 3 + min(2, app.mods.bars[.library]?.count ?? 0), isOwn: picked == nil)
        .toolbar {
            if picked == nil {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    ModBarButtons(bar: .library)
                    NavigationLink(value: Route.listening) { Label("听歌统计", systemImage: "chart.bar") }
                    NavigationLink(value: Route.history) { Label("最近播放", systemImage: "clock") }
                    NavigationLink(value: Route.downloads) { Label("下载", systemImage: "arrow.down.circle") }
                }
            }
        }
        .onAppear {
            guard shown == nil else { return }
            source = app.shownLibrarySources.first ?? .local
            shown = source
        }
        // 点手表、通知或者别的入口换走时，多选跟着结束
        .onChange(of: source) { _, target in if target != .roaming { app.localRoaming.stopPicking() } }
        .onChange(of: source) { _, target in if shown != target { withAnimation(Motion.gentle) { shown = target } } }
        .onChange(of: shown) { _, target in if let target, target != source { source = target } }
        // 正看着的那一页可能随模组停用而没有了
        .onChange(of: app.shownLibrarySources) { _, list in if !list.contains(source) { source = list.first ?? .local } }
        .navigationDestination(for: Route.self) { RouteView(route: $0, zoom: zoom) }
    }

    @ViewBuilder
    private func page(_ item: LibrarySource) -> some View {
        switch item {
        case .local: LocalShelf()
        case .saved: SavedShelf(zoom: zoom)
        case .roaming: RoamingShelf()
        case .netease: NeteaseShelf(zoom: zoom)
        case .bilibili: BilibiliShelf(zoom: zoom)
        case .youtube: YouTubeShelf(zoom: zoom)
        case .server: ServerShelf(zoom: zoom)
        case .mods: ModShelf(zoom: zoom)
        }
    }
}

private struct SourceBar: View {
    @Binding var selection: LibrarySource
    @Environment(AppModel.self) private var app
    @Namespace private var pill

    var body: some View {
        ScrollViewReader { reader in
            ScrollView(.horizontal) {
                HStack(spacing: 6) {
                    ForEach(app.shownLibrarySources) { item in
                        let isSelected = item == selection
                        Button { selection = item } label: {
                            app.title(of: item)
                                .font(.subheadline.weight(isSelected ? .semibold : .medium))
                                .foregroundStyle(isSelected ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                                .padding(.horizontal, 15)
                                .padding(.vertical, 8)
                                .background {
                                    if isSelected { Capsule().fill(.tint.opacity(0.15)).matchedGeometryEffect(id: "pill", in: pill) }
                                }
                                .contentShape(.capsule)
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(isSelected ? .isSelected : [])
                        .id(item)
                    }
                }
                .animation(Motion.snappy, value: selection)
            }
            .contentMargins(.horizontal, 14, for: .scrollContent)
            .scrollIndicators(.hidden)
            // 折叠屏合上时时间在右侧，标签不能滑到它底下
            .clipped()
            .onChange(of: selection) { _, item in withAnimation(Motion.gentle) { reader.scrollTo(item, anchor: .center) } }
            // 分屏变窄后，选中的那个可能落到外面
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { _ in reader.scrollTo(selection, anchor: .center) }
        }
        .padding(.top, 4)
        .padding(.bottom, 8)
        .haptic(.selection, trigger: selection)
    }
}

// MARK: 收藏

/// 收藏的平台歌单、专辑和歌手，以及按听歌时间算出来的热点
private struct SavedShelf: View {
    private enum Section: String, CaseIterable { case playlists, artists, hot }

    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @AppStorage("library.saved.section") private var section = Section.playlists
    @State private var saved: [CollectionRef]?
    @State private var hot: [Bool: [ListenedSong]] = [:]
    @State private var filter = ""
    @State private var isManaging = false
    @State private var isImporting = false

    var body: some View {
        VStack(spacing: 14) {
            Picker("分类", selection: $section) {
                Text("歌单").tag(Section.playlists)
                Text("歌手").tag(Section.artists)
                Text("热点").tag(Section.hot)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 20)
            switch section {
            case .playlists:
                tools
                list(saved?.filter { $0.kind != .artist }, empty: "打开平台上的歌单或专辑，点右上角的星标，就会收在这里", symbol: "star")
            case .artists:
                tools
                list(saved?.filter { $0.kind == .artist }, empty: "打开歌手主页，点右上角的星标，就会收在这里", symbol: "music.microphone")
            case .hot:
                hotRow("本周热点", detail: "最近 7 天听了 10 分钟以上的歌", monthly: false)
                hotRow("本月热点", detail: "最近 30 天听了 30 分钟以上的歌", monthly: true)
            }
        }
        .onChange(of: section) { filter = "" }
        .sheet(isPresented: $isManaging) { ManageCollectionsSheet(items: shownItems, others: (saved ?? []).filter { !shownItems.contains($0) }) }
        .task(id: app.libraryRevision) {
            let list = (try? await app.core.savedCollections()) ?? saved ?? []
            if list != saved { withAnimation(Motion.gentle) { saved = list } }
        }
        .task(id: section == .hot ? app.activityRevision : nil) {
            guard section == .hot else { return }
            let week = try? await app.core.hotSongs(monthly: false), month = try? await app.core.hotSongs(monthly: true)
            withAnimation(Motion.gentle) { hot = [false: week ?? [], true: month ?? []] }
        }
    }

    private var shownItems: [CollectionRef] { (saved ?? []).filter { ($0.kind == .artist) == (section == .artists) } }

    private var tools: some View {
        HStack(spacing: 10) {
            if section == .artists, app.accounts.netease != nil || app.accounts.youtube != nil {
                ShelfButton(isImporting ? "正在导入…" : "导入我关注的歌手", symbol: "person.crop.circle.badge.plus") {
                    isImporting = true
                    app.perform {
                        defer { isImporting = false }
                        let count = try await app.core.importFollowedArtists().intValue
                        app.show(count > 0 ? "新增 \(count) 位歌手" : "没有新的关注歌手")
                    }
                }
                .disabled(isImporting)
            }
            ShelfButton("整理", symbol: "checklist") { isManaging = true }.disabled(shownItems.isEmpty)
        }
        .padding(.horizontal, 20)
    }

    @ViewBuilder
    private func list(_ items: [CollectionRef]?, empty: LocalizedStringKey, symbol: String) -> some View {
        if let items {
            // 筛着的时候取消收藏，剩得再少也要能把字删掉
            if items.count > 8 || !filter.isEmpty { FilterField(text: $filter).padding(.horizontal, 20) }
            let shown = items.matching(filter)
            if items.isEmpty {
                ContentUnavailableView("还没有收藏", systemImage: symbol, description: Text(empty)).padding(.top, 40)
            } else if shown.isEmpty {
                ContentUnavailableView.search(text: filter).padding(.top, 30)
            }
            CollectionRows(items: shown, zoom: zoom) { item in
                Button("取消收藏", systemImage: "star.slash", role: .destructive) { app.setSaved(item, false) }
            }
        } else {
            RowPlaceholder()
        }
    }

    private func hotRow(_ title: LocalizedStringKey, detail: LocalizedStringKey, monthly: Bool) -> some View {
        let songs = hot[monthly] ?? []
        return NavigationLink(value: Route.hot(monthly: monthly)) {
            ShelfRow(covers: distinctCovers(songs.map(\.song)), symbol: "flame") {
                Text(title)
            } detail: {
                if songs.isEmpty { Text(detail) } else { Text("\(songs.count) 首") }
            }
        }
        .buttonStyle(.plain)
    }
}

// MARK: 平台

private struct NeteaseShelf: View {
    private enum Section: String, CaseIterable { case playlists, albums, artists, podcasts }

    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @AppStorage("library.netease.section") private var section = Section.playlists

    var body: some View {
        if let account = app.accounts.netease {
            VStack(spacing: 14) {
                Picker("分类", selection: $section) {
                    Text("歌单").tag(Section.playlists)
                    Text("专辑").tag(Section.albums)
                    Text("歌手").tag(Section.artists)
                    Text("播客").tag(Section.podcasts)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 20)
                if section == .playlists {
                    CollectionRows(
                        items: [.make(platform: .netease, kind: .cloudDrive, id: account.userId, title: String(localized: "云盘"), coverUrl: nil)], zoom: zoom,
                        detail: { _ in Text("自己上传到网易云的歌") }
                    )
                }
                let section = section
                RemoteRows(key: "netease-\(account.userId)-\(section.rawValue)-\(section == .podcasts ? app.podcasts.edits : section == .playlists ? app.neteaseEditCount : 0)", zoom: zoom) { core in
                    switch section {
                    case .playlists: try await core.remotePlaylists(platform: .netease, serverId: nil)
                    case .albums: try await core.remoteAlbums(platform: .netease)
                    case .artists: try await core.followedArtists(platform: .netease)
                    case .podcasts: try await core.subscribedPodcasts()
                    }
                }
                .id("\(account.userId)-\(section.rawValue)")
            }
        } else {
            SignInPrompt(site: .netease, title: "登录网易云音乐", detail: "登录后这里会有你的歌单、收藏的专辑、关注的歌手和云盘")
        }
    }
}

private struct BilibiliShelf: View {
    private enum Section: String, CaseIterable { case folders, collected }

    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @AppStorage("library.bilibili.section") private var section = Section.folders

    var body: some View {
        if let account = app.accounts.bilibili {
            VStack(spacing: 14) {
                Picker("分类", selection: $section) {
                    Text("收藏夹").tag(Section.folders)
                    Text("合集").tag(Section.collected)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 20)
                if section == .folders {
                    CollectionRows(
                        items: [.make(platform: .bilibili, kind: .watchLater, id: account.userId, title: String(localized: "稍后再看"), coverUrl: nil)], zoom: zoom,
                        detail: { _ in Text("在哔哩哔哩里标记的视频") }
                    )
                }
                let section = section
                RemoteRows(key: "bilibili-\(account.userId)-\(section.rawValue)", zoom: zoom) { core in
                    section == .folders ? try await core.remotePlaylists(platform: .bilibili, serverId: nil) : try await core.remoteAlbums(platform: .bilibili)
                }
                .id("\(account.userId)-\(section.rawValue)")
            }
        } else {
            SignInPrompt(site: .bilibili, title: "登录哔哩哔哩", detail: "登录后这里会有你的收藏夹、收藏的合集和稍后再看")
        }
    }
}

private struct YouTubeShelf: View {
    private enum Section: String, CaseIterable { case playlists, artists }

    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @AppStorage("library.youtube.section") private var section = Section.playlists

    var body: some View {
        VStack(spacing: 14) {
            NavigationLink(value: Route.youtubeHome) {
                ShelfRow(covers: [], symbol: "sparkles") { Text("首页推荐") } detail: { Text(app.accounts.youtube == nil ? "大家都在听的" : "按你的口味推荐") }
            }
            .buttonStyle(.plain)
            if let account = app.accounts.youtube {
                Picker("分类", selection: $section) {
                    Text("歌单").tag(Section.playlists)
                    Text("歌手").tag(Section.artists)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 20)
                let section = section
                RemoteRows(key: "youtube-\(account.userId)-\(section.rawValue)", zoom: zoom) { core in
                    section == .playlists ? try await core.remotePlaylists(platform: .youtube, serverId: nil) : try await core.followedArtists(platform: .youtube)
                }
                .id("\(account.userId)-\(section.rawValue)")
            } else {
                SignInPrompt(site: .youtube, title: "登录 YouTube Music", detail: "登录后这里会有你的歌单和关注的歌手")
            }
        }
    }
}

private struct ServerShelf: View {
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @State private var addsServer = false

    var body: some View {
        VStack(spacing: 14) {
            if app.accounts.servers.isEmpty {
                ContentUnavailableView {
                    Label("连上自己的音乐服务器", systemImage: "server.rack")
                } description: {
                    Text("支持 Navidrome 等兼容 Subsonic 的服务器")
                } actions: {
                    Button("添加音乐服务器") { addsServer = true }.buttonStyle(.bordered).buttonBorderShape(.capsule)
                }
                .padding(.top, 40)
            }
            ForEach(app.accounts.servers, id: \.id) { server in
                NavigationLink(value: Route.server(id: server.id, name: server.name)) {
                    ShelfRow(covers: [], symbol: "server.rack") { Text(server.name) } detail: { Text("专辑、歌手、流派和电台") }
                }
                .buttonStyle(.plain)
                RemoteRows(key: "server-\(server.id)-\(app.servers.playlistEdits(on: server.id))", zoom: zoom) { try await $0.remotePlaylists(platform: .subsonic, serverId: server.id) }
            }
        }
        .sheet(isPresented: $addsServer) { ServerLoginView() }
    }
}

private struct SignInPrompt: View {
    let site: LoginSite
    let title: LocalizedStringKey
    let detail: LocalizedStringKey
    @State private var showsLogin = false

    var body: some View {
        ContentUnavailableView {
            Label(title, systemImage: "person.crop.circle.badge.plus")
        } description: {
            Text(detail)
        } actions: {
            Button("登录") { showsLogin = true }.buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
        }
        .padding(.top, 60)
        .sheet(isPresented: $showsLogin) { SignInSheet(site: site) }
    }
}

// MARK: 行

/// 封面、名字、一行说明，点开进详情
struct ShelfRow<Title: View, Detail: View>: View {
    let covers: [String]
    var symbol = "music.note.list"
    var isRound = false
    @ViewBuilder let title: Title
    @ViewBuilder let detail: Detail

    var body: some View {
        HStack(spacing: 14) {
            MosaicCover(covers: covers, size: 54, cornerRadius: isRound ? 27 : 9, symbol: symbol)
            VStack(alignment: .leading, spacing: 3) {
                title
                detail.font(.subheadline).foregroundStyle(.secondary)
            }
            .lineLimit(1)
            Spacer(minLength: 0)
            Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 1)
        .contentShape(.rect)
    }
}

/// 一组平台歌单、专辑或歌手；大屏排成两列
struct CollectionRows<Actions: View>: View {
    let items: [CollectionRef]
    let zoom: Namespace.ID
    var detail: ((CollectionRef) -> Text)?
    @ViewBuilder let actions: (CollectionRef) -> Actions

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 320), spacing: 0, alignment: .top)], spacing: 14) {
            ForEach(items, id: \.key) { item in
                NavigationLink(value: Route.collection(item)) {
                    ShelfRow(covers: [item.coverUrl].compactMap { $0 }, symbol: item.symbol, isRound: item.kind == .artist) {
                        Text(item.title)
                    } detail: {
                        detail?(item) ?? text(item)
                    }
                    .zoomSource(item.key, in: zoom)
                }
                .buttonStyle(.plain)
                .heldMenu(covers: [item.coverUrl].compactMap { $0 }, symbol: item.symbol, isRound: item.kind == .artist, title: Text(verbatim: item.title), detail: detail?(item) ?? text(item)) { actions(item) }
            }
        }
    }

    private func text(_ item: CollectionRef) -> Text {
        if item.kind == .podcast, item.trackCount > 0 {
            let count = String(localized: "共 \(Int(item.trackCount)) 期")
            return Text(verbatim: item.subtitle.isEmpty ? count : "\(count) · \(item.subtitle)")
        }
        if item.trackCount > 0, item.subtitle.isEmpty { return Text("\(item.trackCount) 首") }
        if item.trackCount > 0 { return Text("\(item.trackCount) 首 · \(item.subtitle)") }
        return Text(item.subtitle.isEmpty ? String(localized: item.platform.displayName) : item.subtitle)
    }
}

extension CollectionRows where Actions == EmptyView {
    init(items: [CollectionRef], zoom: Namespace.ID, detail: ((CollectionRef) -> Text)? = nil) {
        self.init(items: items, zoom: zoom, detail: detail) { _ in EmptyView() }
    }
}

/// 列表里的一组，没有标题的不写
struct RowGroup: Sendable {
    var title = ""
    let items: [CollectionRef]
}

/// 从平台取一组列表。来回滑动不会重复请求，下拉别处改动后 `key` 变了才重新取
struct RemoteRows: View {
    let key: String
    let zoom: Namespace.ID
    /// 模组的哪个来源，没取到时原因要问它
    var source: String?
    /// 上面已经有登录的提示了，没有内容时不用再说一遍
    var isQuiet = false
    let load: @Sendable (MusicCore) async throws -> [RowGroup]

    @Environment(AppModel.self) private var app
    @State private var state = Loadable<[RowGroup]>.loading
    @State private var attempt = 0
    @State private var loaded: String?
    @State private var filter = ""

    var body: some View {
        VStack(spacing: 14) {
            switch state {
            case .loading: RowPlaceholder()
            case .failed(let kind): if !isQuiet { FailureView(kind: kind, source: source) { attempt += 1 }.padding(.top, 30) }
            case .ready(let groups) where groups.allSatisfy(\.items.isEmpty): if !isQuiet { ContentUnavailableView("这里还是空的", systemImage: "music.note.list").padding(.top, 30) }
            case .ready(let groups):
                // 筛着的时候退订到只剩几个，框没了就清不掉
                if !filter.isEmpty || groups.reduce(0, { $0 + $1.items.count }) > 8 { FilterField(text: $filter).padding(.horizontal, 20) }
                let shown = filtered(groups)
                if shown.isEmpty { ContentUnavailableView.search(text: filter).padding(.top, 30) }
                ForEach(shown, id: \.title) { group in
                    if !group.title.isEmpty {
                        SectionTitle(Text(verbatim: group.title)) { Text(group.items.count, format: .number).monospacedDigit().foregroundStyle(.secondary) }
                            .padding(.top, 8).accessibilityElement(children: .combine)
                    }
                    CollectionRows(items: group.items, zoom: zoom)
                }
            }
        }
        .task(id: "\(key)-\(attempt)") {
            guard loaded != key else { return }
            do {
                let list = try await load(app.core)
                // 取的时候换了账号
                guard !Task.isCancelled else { return }
                loaded = key
                withAnimation(Motion.gentle) { state = .ready(list) }
            } catch {
                guard !error.isCancellation, !Task.isCancelled else { return }
                withAnimation(Motion.gentle) { state = .failed(error.kind) }
            }
        }
    }
    private func filtered(_ groups: [RowGroup]) -> [RowGroup] {
        guard !filter.trimmed.isEmpty else { return groups }
        return groups.map { .init(title: $0.title, items: $0.items.matching(filter)) }.filter { !$0.items.isEmpty }
    }
}

extension RemoteRows {
    init(key: String, zoom: Namespace.ID, load: @escaping @Sendable (MusicCore) async throws -> [CollectionRef]) {
        self.init(key: key, zoom: zoom) { [RowGroup(items: try await load($0))] }
    }
}

extension [CollectionRef] {
    func matching(_ query: String) -> [CollectionRef] {
        let filter = TextFilter(query: query)
        return self.filter { filter.matches(texts: [$0.title, $0.subtitle]) }
    }
}

/// 列表顶上的筛选框
struct FilterField: View {
    @Binding var text: String

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
            TextField("筛选", text: $text).autocorrectionDisabled().submitLabel(.done)
            if !text.isEmpty {
                Button { text = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.tertiary).frame(width: 38, height: 38).contentShape(.rect) }
                    .padding(.trailing, -10)
                    .buttonStyle(.plain)
                    .accessibilityLabel("清除")
            }
        }
        .font(.subheadline)
        .padding(.horizontal, 12)
        .frame(height: 38)
        .background(Color(.tertiarySystemFill), in: .capsule)
    }
}

/// 列表顶上的操作，几个并排时平分宽度
struct ShelfButton: View {
    private let title: LocalizedStringKey
    private let symbol: String
    private let action: () -> Void
    @Environment(\.isEnabled) private var isEnabled

    init(_ title: LocalizedStringKey, symbol: String, action: @escaping () -> Void) {
        self.title = title
        self.symbol = symbol
        self.action = action
    }

    var body: some View {
        Button(action: action) { ShelfButtonLabel(title: title, symbol: symbol) }
            .buttonStyle(.pressable(0.95))
            .opacity(isEnabled ? 1 : 0.5)
    }
}

struct ShelfButtonLabel: View {
    let title: LocalizedStringKey
    let symbol: String

    var body: some View {
        HStack(spacing: 5) {
            Image(systemName: symbol).accessibilityHidden(true)
            Text(title)
        }
        .font(.footnote.weight(.semibold))
        .lineLimit(1)
        .minimumScaleFactor(0.5)
        .padding(.horizontal, 6)
        .frame(maxWidth: .infinity)
        .frame(height: 38)
        .foregroundStyle(.tint)
        .background(.tint.opacity(0.12), in: .capsule)
        .contentShape(.capsule)
    }
}

/// 收藏的歌单和歌手：拖动排序、一次取消几个
private struct ManageCollectionsSheet: View {
    @State var items: [CollectionRef]
    /// 不在这一栏里的，保存顺序时要一起带上
    let others: [CollectionRef]
    @State private var selection: Set<String> = []
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(selection: $selection) {
                ForEach(items, id: \.key) { item in
                    HStack(spacing: 12) {
                        CoverImage(reference: item.coverUrl, size: 44, cornerRadius: item.kind == .artist ? 22 : 7, symbol: item.symbol)
                        Text(item.title).lineLimit(1)
                    }
                }
                .onMove { source, target in
                    items.move(fromOffsets: source, toOffset: target)
                    let keys = (items + others).map(\.key)
                    app.perform { try await app.core.reorderCollections(keys: keys) }
                }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle(selection.isEmpty ? String(localized: "整理收藏") : String(localized: "已选 \(selection.count) 个"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    let isAll = selection.count == items.count
                    Button(isAll ? "取消全选" : "全选") { selection = isAll ? [] : Set(items.map(\.key)) }
                }
                ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } }
                ToolbarItem(placement: .bottomBar) {
                    Button("取消收藏", systemImage: "star.slash", role: .destructive) {
                        let before = items, gone = items.filter { selection.contains($0.key) }
                        change { try await app.core.setCollectionsSaved(refs: gone, saved: false, order: []) }
                        withAnimation(Motion.gentle) { items.removeAll { selection.contains($0.key) } }
                        selection = []
                        app.show("已取消收藏 \(gone.count) 个", symbol: "star.slash", action: .init(title: "撤销") {
                            bringBack(gone, before: before)
                        })
                        if items.isEmpty { dismiss() }
                    }
                    .labelStyle(.titleAndIcon)
                    .disabled(selection.isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    /// 取消之后又拖过顺序的话，照现在的来，只把拿掉的放回去。没写成时提示换掉了撤销，要能再试
    private func bringBack(_ gone: [CollectionRef], before: [CollectionRef]) {
        let names = (before + others).map(\.key), back = Set(gone.map(\.key))
        let refs = Dictionary(before.map { ($0.key, $0) }) { first, _ in first }
        withAnimation(Motion.gentle) { items = items.map(\.key).restoring(back, from: names).compactMap { refs[$0] } }
        change(orElse: { app.show($0.words, symbol: $0.kind.symbol, action: .init(title: "重试") { bringBack(gone, before: before) }) }) {
            let now = try await app.core.savedCollections().map(\.key)
            try await app.core.setCollectionsSaved(refs: gone, saved: true, order: now.restoring(back, from: names))
        }
    }

    /// 没写成时照实际存着的来显示
    private func change(orElse: ((any Error) -> Void)? = nil, _ work: @escaping () async throws -> Void) {
        app.perform {
            do { try await work() } catch {
                if let now = try? await app.core.savedCollections() {
                    let rest = Set(others.map(\.key))
                    withAnimation(Motion.gentle) { items = now.filter { !rest.contains($0.key) } }
                }
                guard let orElse else { throw error }
                orElse(error)
            }
        }
    }
}

extension Array where Element: Hashable {
    /// 把拿走的几项放回原来挨着的那一项后面，剩下的照现在的先后
    func restoring(_ gone: Set<Element>, from before: [Element]) -> [Element] {
        var result = filter { !gone.contains($0) }
        for (index, item) in before.enumerated() where gone.contains(item) {
            let place = before[..<index].last { result.contains($0) }.flatMap(result.firstIndex) ?? -1
            result.insert(item, at: place + 1)
        }
        return result
    }
}

/// 设置里调整媒体库标签的先后
struct LibraryTabsPage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        List {
            Section {
                ForEach(app.shownLibrarySources) { app.title(of: $0) }.onMove { source, target in
                    var next = app.shownLibrarySources
                    next.move(fromOffsets: source, toOffset: target)
                    settings.librarySources = next + settings.librarySources.filter { !next.contains($0) }
                }
            } footer: { Text("拖动调整媒体库标签的顺序，进入媒体库时默认打开第一个") }
            Button("恢复默认顺序") { withAnimation(Motion.gentle) { settings.librarySources = LibrarySource.allCases } }
                .disabled(settings.librarySources == LibrarySource.allCases)
        }
        .environment(\.editMode, .constant(.active))
        .navigationTitle("媒体库标签顺序")
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct RowPlaceholder: View {
    var body: some View {
        VStack(spacing: 14) { SkeletonRows(count: 6) }.padding(.horizontal, 20)
    }
}

/// 不重复的前四张封面，拼图用
func distinctCovers(_ songs: [Song]) -> [String] {
    var covers: [String] = []
    for song in songs where covers.count < 4 {
        if let cover = song.coverUrl, !covers.contains(cover) { covers.append(cover) }
    }
    return covers
}
