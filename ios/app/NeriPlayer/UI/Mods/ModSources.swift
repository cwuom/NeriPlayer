import NeriCore
import SwiftUI

extension ModSource {
    var title: String {
        switch platform {
        case "tx": String(localized: "QQ 音乐")
        case "kg": String(localized: "酷狗音乐")
        case "wy": String(localized: Platform.netease.displayName)
        default: name
        }
    }

    /// 换了账号，原来的歌单和推荐都不再属于它，更新了模组也要重新取。重新登录好了，刚才没取到的也再取一次
    var accountKey: String { "\(id)-\(owner)-\(login.name)" }
}

extension Collection where Element == ModSource {
    /// 都出自同一个模组时直接用它的名字，不止一个才合成一个标签
    var tabTitle: String {
        let names = Set(map(\.family))
        return names.count == 1 && names.first != "" ? names.first! : String(localized: Platform.mod.displayName)
    }
}

extension AppModel {
    var searchPlatforms: [Platform] { settings.content.searchPlatforms(hasServer: !accounts.servers.isEmpty, hasMods: !mods.searchSources.isEmpty) }
    func title(of platform: Platform) -> Text { platform == .mod ? Text(verbatim: mods.searchSources.tabTitle) : Text(platform.displayName) }
}

extension CollectionRef {
    /// 歌单出自模组的哪个来源
    var modSource: String? { platform == .mod ? String(id.prefix { $0 != ":" }) : nil }
}

/// 好几个来源时挑一个看
struct ModSourceChips: View {
    let sources: [ModSource]
    let selected: ModSource
    let select: (ModSource) -> Void

    var body: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(sources, id: \.id) { source in Chip(title: Text(verbatim: source.title), isSelected: source.id == selected.id) { select(source) } }
            }
        }
        .contentMargins(.horizontal, 20, for: .scrollContent)
        .scrollIndicators(.hidden)
    }
}

/// 登录过期了在哪里都提醒，还没登录的只在用得到账号的地方提醒
struct ModSignInNotice: View {
    let source: ModSource
    var needsAccount = false
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @State private var signsIn = false

    var body: some View {
        if source.login == .expired || needsAccount && source.login != .notNeeded {
            HStack(spacing: 14) {
                Image(systemName: source.login == .expired ? "exclamationmark.arrow.circlepath" : "person.crop.circle.badge.plus")
                    .font(.title2).foregroundStyle(source.login == .expired ? AnyShapeStyle(.orange) : AnyShapeStyle(.tint)).frame(width: 34).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    title.font(.subheadline.weight(.semibold))
                    detail.font(.footnote).foregroundStyle(.secondary)
                }
                .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                button.font(.subheadline.weight(.semibold)).buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
            }
            .padding(14)
            .background(.fill.quaternary, in: .rect(cornerRadius: 18, style: .continuous))
            .padding(.horizontal, 20)
            .sheet(isPresented: $signsIn) { if let mod = app.mods.info(source.id) { ModSignInSheet(mod: mod) } }
        }
    }

    private var title: Text { source.login == .expired ? Text("登录已过期") : Text("登录\(source.title)") }

    private var detail: Text {
        switch source.login {
        case .expired: Text(verbatim: source.accountName ?? source.title)
        case .notAllowed: Text("需要先允许“登录账号”权限")
        default: Text("登录后这里会有你的歌单")
        }
    }

    @ViewBuilder
    private var button: some View {
        switch source.login {
        case .notAllowed: Button("去允许") { router.open(.mod(source.id)) }
        case .expired: Button("重新登录") { signsIn = true }
        default: Button("登录") { signsIn = true }
        }
    }
}

/// 媒体库里模组音源的歌单
struct ModShelf: View {
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @AppStorage("library.mods.source") private var chosen = ""
    @State private var isNaming = false
    @State private var refreshes = 0
    @AppStorage("library.mods.section") private var section = Part.playlists

    private enum Part: String { case playlists, albums, artists }

    var body: some View {
        let sources = app.mods.librarySources
        if let source = sources.first(where: { $0.id == chosen }) ?? sources.first {
            VStack(spacing: 14) {
                if sources.count > 1 { ModSourceChips(sources: sources, selected: source) { chosen = $0.id } }
                // 模组自己画的一页，歌单这些都由它来安排
                if let page = source.page {
                    ModPageTab(link: page)
                } else if let page = source.libraryPage {
                    ModSignInNotice(source: source, needsAccount: true)
                    ModPageTab(link: page, source: source, create: source.canCreate && source.login == .notNeeded ? { isNaming = true } : nil)
                } else {
                    shelf(of: source)
                }
            }
            .modifier(ModPlaylistNaming(isPresented: $isNaming, action: "创建") { name in
                app.perform {
                    let made = try await app.mods.createPlaylist(in: source, name: name)
                    app.show("已新建「\(made.title)」")
                }
            })
        }
    }

    @ViewBuilder
    private func shelf(of source: ModSource) -> some View {
        let parts = parts(of: source), part = parts.contains(section) ? section : parts.first
        ModSignInNotice(source: source, needsAccount: true)
        if source.hasRadio { ModStationRow(source: source) }
        if parts.count > 1 {
            Picker("分类", selection: .init(get: { part ?? .playlists }, set: { section = $0 })) {
                ForEach(parts, id: \.self) { Text($0 == .playlists ? "歌单" : $0 == .albums ? "专辑" : "歌手").tag($0) }
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 20)
        }
        if let part {
            if source.login == .notNeeded {
                HStack(spacing: 10) {
                    if source.canCreate, part == .playlists { ShelfButton("新建", symbol: "plus") { isNaming = true }.accessibilityLabel("新建歌单") }
                    ShelfButton("刷新", symbol: "arrow.clockwise") { refreshes += 1 }
                }
                .padding(.horizontal, 20)
            }
            if part == .playlists {
                RemoteRows(
                    key: "mod-\(source.accountKey)-\(app.mods.playlistRevision)-\(refreshes)", zoom: zoom, source: source.id, isQuiet: source.login != .notNeeded
                ) { [id = source.id] core in try await core.mods.sources.playlistGroups(sourceId: id).map { RowGroup(title: $0.title, items: $0.playlists) } }
                    // 换了账号就不能再露出上一个账号的
                    .id("\(source.id)-\(source.owner)")
            } else if source.login == .notNeeded {
                ModSavedRows(source: source, showsArtists: part == .artists, key: "\(source.accountKey)-\(refreshes)", zoom: zoom).id("\(source.id)-\(source.owner)-\(part.rawValue)")
            }
        }
    }

    private func parts(of source: ModSource) -> [Part] {
        (source.hasPlaylists ? [.playlists] : []) + (source.hasAlbums ? [.albums] : []) + (source.hasArtists ? [.artists] : [])
    }
}

/// 给模组音源里的新歌单起名
struct ModPlaylistNaming: ViewModifier {
    @Binding var isPresented: Bool
    let action: LocalizedStringKey
    let create: (String) -> Void
    @State private var name = ""

    func body(content: Content) -> some View {
        content.alert("新建歌单", isPresented: $isPresented) {
            TextField("歌单名称", text: $name)
            Button("取消", role: .cancel) { name = "" }
            Button(action) {
                let wanted = name.trimmed
                name = ""
                if !wanted.isEmpty { create(wanted) }
            }
        }
    }
}

/// 搜索页还没输入时，模组音源自己的推荐
struct ModFrontPage: View {
    let source: ModSource
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @State private var sections = Loadable<[DetailSection]>.loading
    @State private var loaded: String?
    @State private var refreshes = 0
    /// 音源自己分的类，空的是全部
    @State private var topic: String?
    /// 后面还有内容时从哪里接着取
    @State private var next: String?
    @State private var isLoadingMore = false
    /// 每次从头取都是新的一张。等下一页时换过分类，哪怕又换了回来，取回来的也不能再接上去
    @State private var list = UUID()

    private var key: String { "\(source.accountKey)-\(refreshes)-\(topic ?? "")" }

    // 只占列表的一行，推荐变了也不会重新开始载入
    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            ModSignInNotice(source: source)
            if source.canExplore {
                if !source.topics.isEmpty { topics }
                switch sections {
                case .loading: ProgressView().frame(maxWidth: .infinity).padding(.top, 90)
                case .failed(let kind): FailureView(kind: kind, source: source.id) { refreshes += 1 }.padding(.top, 40)
                case .ready(let list) where list.isEmpty: ContentUnavailableView("这里还没有内容", systemImage: "music.note.list").padding(.top, 40)
                case .ready(let list): content(list)
                }
            } else {
                ContentUnavailableView("搜索\(source.title)", systemImage: "magnifyingglass", description: Text("这个来源只支持搜索，在上面输入关键词试试")).padding(.top, 40)
            }
        }
        .buttonStyle(.borderless)
        .task(id: key) { await load() }
    }

    private var topics: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                Chip(title: Text("全部"), isSelected: topic == nil) { topic = nil }
                ForEach(source.topics, id: \.id) { item in Chip(title: Text(verbatim: item.title), isSelected: topic == item.id) { topic = item.id } }
            }
        }
        .contentMargins(.horizontal, 20, for: .scrollContent)
        .scrollIndicators(.hidden)
    }

    private func content(_ list: [DetailSection]) -> some View {
        Group {
            HStack {
                Text(verbatim: source.accountName ?? source.title).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                Spacer()
                Button("刷新", systemImage: "arrow.clockwise") { refreshes += 1 }.labelStyle(.iconOnly).font(.subheadline.weight(.semibold))
            }
            .padding(.horizontal, 20)
            ForEach(Array(list.enumerated()), id: \.offset) { _, section in DetailShelf(section: section, fillsPage: false, zoom: zoom) }
            if let next {
                Button { more(next) } label: {
                    Group { if isLoadingMore { ProgressView() } else { Text("加载更多").font(.subheadline.weight(.medium)) } }.frame(maxWidth: .infinity, minHeight: 44)
                }
                .disabled(isLoadingMore)
            }
        }
    }

    private func load() async {
        guard source.canExplore, loaded != key else { return }
        // 只是重新取一遍时先留着原来的
        if loaded.map({ $0.hasPrefix("\(source.accountKey)-") && $0.hasSuffix("-\(topic ?? "")") }) != true {
            // 列表已经收起来了，切回原来那一类也要重新取
            (loaded, next, sections) = (nil, nil, .loading)
        }
        do {
            let page = try await app.mods.core.sources.explore(sourceId: source.id, topic: topic, cursor: nil)
            guard !Task.isCancelled else { return }
            (list, isLoadingMore) = (UUID(), false)
            loaded = key
            next = page.next
            withAnimation(Motion.gentle) { sections = .ready(page.sections) }
        } catch {
            guard !error.isCancellation, !Task.isCancelled else { return }
            withAnimation(Motion.gentle) { sections = .failed(error.kind) }
        }
    }

    private func more(_ cursor: String) {
        isLoadingMore = true
        let asked = list
        app.perform {
            defer { if asked == list { isLoadingMore = false } }
            let page = try await app.mods.core.sources.explore(sourceId: source.id, topic: topic, cursor: cursor)
            guard asked == list, let shown = sections.value else { return }
            next = page.next
            withAnimation(Motion.gentle) { sections = .ready(shown + page.sections) }
        }
    }
}

/// “添加到歌单”里模组音源的那一页
struct ModPlaylistTargets: View {
    let source: ModSource
    let playlists: Loadable<[CollectionRef]>
    let retry: () -> Void
    /// 没有歌单时按给的名字新建一张
    let choose: (CollectionRef?, String) -> Void
    @State private var isNaming = false

    var body: some View {
        Section {
            ModSignInNotice(source: source, needsAccount: true).padding(.horizontal, -20)
            if source.canCreate, source.login == .notNeeded {
                Button { isNaming = true } label: { Label("新建歌单", systemImage: "plus.circle.fill") }
                    .modifier(ModPlaylistNaming(isPresented: $isNaming, action: "创建并添加") { choose(nil, $0) })
            }
            switch playlists {
            case .loading: ProgressView().frame(maxWidth: .infinity)
            case .failed(let kind): if source.login == .notNeeded { FailureView(kind: kind, source: source.id, retry: retry) }
            case .ready(let list):
                ForEach(list, id: \.key) { item in
                    Button { choose(item, "") } label: {
                        ShelfLabel(cover: item.coverUrl, symbol: item.symbol, title: item.title, count: item.trackCount > 0 ? item.trackCount : nil)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .listRowSeparator(.hidden)
    }
}
