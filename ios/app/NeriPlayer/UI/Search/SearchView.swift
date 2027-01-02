import NeriCore
import SwiftUI

/// 带 `@AppStorage` 的视图，系统每次都当它变了，切到哪个标签都要把整页重算一遍。外面包一层什么都不带的就不会
struct SearchView: View {
    var body: some View { SearchContent() }
}

private struct SearchContent: View {
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @State private var text = ""
    /// 真正提交过的关键词，打字时不发请求
    @State private var query = ""
    @State private var kind = SearchKind.songs
    /// 模组的来源自己分的类
    @State private var modKind = ""
    @State private var serverId: String?
    @AppStorage("search.mods.source") private var chosenSource = ""
    @State private var results = Loadable<PagedResults>.ready(PagedResults())
    @State private var history: [String] = []
    @State private var suggestions: [String] = []
    @State private var attempt = 0
    /// 现在列着的是哪一次搜索的结果
    @State private var found: SearchKey?
    @State private var isSelecting = false
    @State private var selection: Set<String> = []
    /// 多选按钮有多高，第一次量到之前先用一行的
    @State private var barHeight: CGFloat = 66
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Namespace private var zoom

    private struct SearchKey: Equatable {
        var query: String
        var platform: Platform
        var kind: SearchKind
        var modKind: String?
        /// 哪台服务器、模组的哪个来源，或者 YouTube 的哪个账号
        var source: String?
        var attempt: Int
        /// YouTube 的地区、语言和要不要藏起露骨内容
        var rules: String
        /// 本地的歌删了、改了名都要跟上
        var library: Int64
    }

    /// 联想的是哪里的词，换了地方就不能再用原来的
    private struct Typing: Equatable {
        var word: String
        var platform: Platform
        var source: String?
    }

    private var platforms: [Platform] { app.searchPlatforms }
    private var platform: Platform { platforms.contains(app.settings.searchPlatform) ? app.settings.searchPlatform : platforms[0] }
    private var modSource: ModSource? {
        guard platform == .mod else { return nil }
        let sources = app.mods.searchSources
        return sources.first { $0.id == chosenSource } ?? sources.first
    }
    /// 只搜得到歌的来源没有分类
    private var ownKind: ModSourceKind? { modSource.flatMap { source in source.kinds.first { $0.id == modKind } ?? source.kinds.first } }
    /// 没选过服务器，或者选的那台删掉了，就用第一台
    private var server: String? { app.accounts.servers.first { $0.id == serverId }?.id ?? app.accounts.servers.first?.id }
    private var source: String? { platform == .mod ? modSource?.accountKey : platform == .subsonic ? server : platform == .youtube ? app.accounts.youtube?.userId : nil }
    private var wanted: SearchKey { SearchKey(query: query, platform: platform, kind: kind, modKind: ownKind?.id, source: source, attempt: attempt, rules: platform == .youtube ? app.settings.content.feedKey : "", library: platform == .local ? app.libraryRevision : 0) }
    private var kinds: [SearchKind] {
        switch platform {
        case .netease: [.songs, .playlists, .albums, .artists, .podcasts]
        case .youtube: [.songs, .videos, .albums, .playlists, .artists]
        case .bilibili: [.songs, .artists]
        case .subsonic: [.songs, .albums, .artists]
        default: []
        }
    }

    /// 选中的是模组自己的一页时，这里显示它。有很多内容要一点点画出来，不能塞进列表的一行里
    private var ownPage: ModPageLink? { (query.isEmpty && typed.isEmpty) || modSource?.canSearch == false ? modSource?.page ?? modSource?.explorePage : nil }

    var body: some View {
        Group {
            if let ownPage {
                ScrollView {
                    filters.padding(.top, 4).padding(.bottom, 10)
                    ModCards(bar: .explore)
                    // 只有音源自己的页面才说得上登录过期
                    if let modSource, modSource.page == nil { ModSignInNotice(source: modSource).padding(.bottom, 10) }
                    ModPageTab(link: ownPage, source: modSource?.page == nil ? modSource : nil).padding(.bottom, 24)
                }
                .buildsRowMenusAtRest()
            } else {
                listing
            }
        }
        .environment(\.editMode, .constant(isSelecting ? .active : .inactive))
        .contentMargins(.bottom, isSelecting ? barHeight + 18 : 0, for: .scrollContent)
        .scrollDismissesKeyboard(.immediately)
        .toolbar { selectionToolbar }
        .toolbarVisibility(isSelecting && sizeClass != .regular ? .hidden : .automatic, for: .tabBar)
        .overlay(alignment: .bottom) {
            if isSelecting {
                BatchBar(songs: foundSongs.filter { selection.contains($0.key) }, height: $barHeight, onDone: { if $0.include(selection) { stopSelecting() } }) { EmptyView() }
            }
        }
        .onChange(of: foundSongs.isEmpty) { _, isEmpty in if isEmpty { stopSelecting() } }
        .pageTitle(isSelecting ? Text("已选 \(selection.count) 首") : Text("探索"), buttons: 2 + min(2, app.mods.bars[.explore]?.count ?? 0), isOwn: !isSelecting)
        // 位置交给系统决定时，iOS 27 的标签栏布局里会没有输入框
        .searchable(text: $text, placement: .navigationBarDrawer(displayMode: .always), prompt: "歌曲、歌手、专辑，或粘贴链接")
        .onSubmit(of: .search) { submit(text) }
        .onChange(of: text) { _, value in if value.isEmpty { withAnimation(Motion.gentle) { query = "" } } }
        .onChange(of: platform) { _, _ in if !kinds.contains(kind) { kind = .songs } }
        .task { history = (try? await app.core.searchHistory()) ?? [] }
        .onChange(of: Typing(word: "", platform: platform, source: source)) { suggestions = [] }
        .task(id: Typing(word: typed, platform: platform, source: source)) { await suggest() }
        .task(id: wanted) { await search() }
        .navigationDestination(for: Route.self) { RouteView(route: $0, zoom: zoom) }
    }

    private var listing: some View {
        List(selection: $selection) {
            Group {
                filters.selectionDisabled().listRowSeparator(.hidden).listRowInsets(.init(top: 4, leading: 0, bottom: 10, trailing: 0))
                if query.isEmpty, typed.isEmpty, app.mods.cards[.explore]?.isEmpty == false {
                    ModCards(bar: .explore).listRowInsets(.init(top: 0, leading: 0, bottom: 14, trailing: 0)).listRowSeparator(.hidden).selectionDisabled()
                }
                if typed != query, !typed.isEmpty {
                    suggestionSection
                } else if let modSource, query.isEmpty || !modSource.canSearch {
                    ModFrontPage(source: modSource, zoom: zoom).id(modSource.id).listRowInsets(.init(top: 6, leading: 0, bottom: 24, trailing: 0)).listRowSeparator(.hidden).selectionDisabled()
                } else if query.isEmpty {
                    SearchLanding(history: history, submit: submit) { word in
                        app.perform {
                            if let word { try await app.core.forgetSearch(query: word) } else { try await app.core.clearSearchHistory() }
                            withAnimation(Motion.gentle) { history = history.filter { word != nil && $0 != word } }
                        }
                    }
                } else {
                    resultSection
                }
            }
            .listRowBackground(Color.clear)
        }
        .listStyle(.plain)
        .buildsRowMenusAtRest()
    }

    // MARK: 多选

    private var foundSongs: [Song] {
        // 正在打字时列表是联想词，不是结果
        guard case .ready(let found) = results, !query.isEmpty, typed == query || typed.isEmpty else { return [] }
        return found.songs
    }

    private func stopSelecting() {
        guard isSelecting else { return }
        withAnimation(Motion.snappy) { isSelecting = false }
        selection = []
    }

    @ToolbarContentBuilder
    private var selectionToolbar: some ToolbarContent {
        let songs = foundSongs
        if !isSelecting {
            ToolbarItemGroup(placement: .topBarTrailing) {
                ModBarButtons(bar: .explore)
                Button("听歌识曲", systemImage: "waveform.badge.magnifyingglass") { router.open(.recognition) }
            }
        }
        if isSelecting {
            ToolbarItem(placement: .topBarLeading) {
                let isAll = selection.count == songs.count
                Button(isAll ? "取消全选" : "全选") { selection = isAll ? [] : Set(songs.map(\.key)) }
            }
            ToolbarItem(placement: .topBarTrailing) { Button("完成", action: stopSelecting) }
        } else if !songs.isEmpty {
            ToolbarItem(placement: .topBarTrailing) {
                Button("多选", systemImage: "checklist") { withAnimation(Motion.snappy) { isSelecting = true } }
            }
        }
    }

    // MARK: 筛选

    private var filters: some View {
        VStack(alignment: .leading, spacing: 12) {
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    ForEach(platforms, id: \.name) { item in
                        Chip(title: app.title(of: item), isSelected: item == platform) { app.settings.searchPlatform = item }
                    }
                }
            }
            .contentMargins(.horizontal, 20, for: .scrollContent)
            .scrollIndicators(.hidden)
            if !kinds.isEmpty {
                Picker("类型", selection: $kind) {
                    ForEach(kinds, id: \.name) { Text(label($0)).tag($0) }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 20)
                .transition(.opacity.combined(with: .move(edge: .top)))
            }
            if let modSource, app.mods.searchSources.count > 1 {
                ModSourceChips(sources: app.mods.searchSources, selected: modSource) { chosenSource = $0.id }.transition(.opacity.combined(with: .move(edge: .top)))
            }
            if let modSource, let ownKind, modSource.kinds.count > 1, !typed.isEmpty {
                Picker("类型", selection: .init(get: { ownKind.id }, set: { modKind = $0 })) {
                    ForEach(modSource.kinds, id: \.id) { item in (item.title.isEmpty ? Text(label(item.type)) : Text(verbatim: item.title)).tag(item.id) }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 20)
                .transition(.opacity.combined(with: .move(edge: .top)))
            }
            if platform == .subsonic, app.accounts.servers.count > 1 {
                Picker("服务器", selection: .init(get: { server }, set: { serverId = $0 })) {
                    ForEach(app.accounts.servers, id: \.id) { Text($0.name).tag(Optional($0.id)) }
                }
                .padding(.horizontal, 12)
            }
        }
        .animation(Motion.gentle, value: platform)
    }

    private func label(_ kind: SearchKind) -> LocalizedStringKey {
        switch kind {
        case .videos: "视频"
        case .playlists: "歌单"
        case .albums: "专辑"
        case .podcasts: "播客"
        case .artists: platform == .bilibili ? "UP 主" : "歌手"
        default: platform == .bilibili ? "视频" : "歌曲"
        }
    }

    // MARK: 联想

    private var typed: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    /// 以前搜过的，打拼音或首字母也点得出来。只放三个，平台的联想不能被挤下去
    private var remembered: [String] {
        let filter = TextFilter(query: typed)
        return Array(history.filter { $0 != typed && filter.matches(texts: [$0]) }.prefix(3))
    }

    private var suggestionSection: some View {
        let remembered = remembered
        return ForEach([typed] + remembered + suggestions.filter { $0 != typed && !remembered.contains($0) }, id: \.self) { word in
            Button { submit(word) } label: {
                HStack(spacing: 14) {
                    Image(systemName: remembered.contains(word) ? "clock" : "magnifyingglass").font(.subheadline).foregroundStyle(.secondary)
                    Text(word).lineLimit(1)
                    Spacer(minLength: 0)
                    Image(systemName: "arrow.up.left").font(.footnote).foregroundStyle(.tertiary)
                }
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .listRowInsets(.init(top: 11, leading: 20, bottom: 11, trailing: 20))
        }
    }

    /// 停下来四分之一秒再问；本地歌曲不用联网，边打边出结果。建议来自网易云，在自己的服务器和模组里搜的词不发过去，模组有自己的
    private func suggest() async {
        let word = typed
        guard !word.isEmpty, word != query else { return suggestions = [] }
        try? await Task.sleep(for: .milliseconds(250))
        guard !Task.isCancelled else { return }
        if platform == .local {
            // 只换要找的词，不动输入框：刚打的空格会被吃掉
            query = word
        } else if platform != .subsonic, platform != .mod {
            let words = (try? await app.core.searchSuggestions(keyword: word)) ?? []
            guard !Task.isCancelled else { return }
            withAnimation(Motion.snappy) { suggestions = words }
        } else if let modSource, modSource.canSuggest {
            let words = (try? await app.mods.core.sources.suggest(sourceId: modSource.id, text: word)) ?? []
            guard !Task.isCancelled else { return }
            withAnimation(Motion.snappy) { suggestions = words }
        }
    }

    // MARK: 结果

    @ViewBuilder
    private var resultSection: some View {
        switch results {
        case .loading:
            SkeletonRows()
        case .failed(let failure):
            if let modSource { ModSignInNotice(source: modSource).listRowSeparator(.hidden).listRowInsets(.init()) }
            FailureView(kind: failure, source: modSource?.id) { attempt += 1 }.listRowSeparator(.hidden)
        case .ready(let found) where found.isEmpty && found.isLoadingMore:
            SkeletonRows()
        case .ready(let found) where found.isEmpty:
            if let failure = found.failure {
                FailureView(kind: failure, source: modSource?.id, retry: loadMore).listRowSeparator(.hidden)
            } else {
                ContentUnavailableView.search(text: query).listRowSeparator(.hidden)
                if found.isWaiting { LoadMoreButton(action: loadMore).listRowSeparator(.hidden) }
            }
        case .ready(let found):
            ForEach(Array(found.songs.enumerated()), id: \.element.key) { index, song in
                SongRow(song: song, isSelecting: isSelecting) { app.player.play(found.songs, at: index) }
                    .listRowBackground(Rectangle().fill(isSelecting && selection.contains(song.key) ? AnyShapeStyle(.tint.opacity(0.12)) : AnyShapeStyle(.clear)))
                    .listRowInsets(.init(top: 7, leading: 20, bottom: 7, trailing: 12))
                    .onAppear { if index >= found.songs.count - 6 { loadMore() } }
            }
            ForEach(Array(found.collections.enumerated()), id: \.element.key) { index, item in
                // 能多选的列表里放 NavigationLink，点一下会打开两层一样的页面，要返回两次
                Button { router.open(.collection(item)) } label: {
                    HStack(spacing: 14) {
                        CoverImage(reference: item.coverUrl, size: 58, cornerRadius: item.kind == .artist ? 29 : 8, symbol: item.symbol)
                            .zoomSource(item.key, in: zoom)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(item.title).lineLimit(1)
                            if !item.subtitle.isEmpty { Text(item.subtitle).font(.subheadline).foregroundStyle(.secondary).lineLimit(1) }
                        }
                        Spacer(minLength: 0)
                        Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).accessibilityHidden(true)
                    }
                    .contentShape(.rect)
                }
                .buttonStyle(.pressable(0.98))
                .selectionDisabled()
                .listRowInsets(.init(top: 8, leading: 20, bottom: 8, trailing: 20))
                .onAppear { if index >= found.collections.count - 6 { loadMore() } }
            }
            if found.isLoadingMore {
                ProgressView().frame(maxWidth: .infinity).listRowSeparator(.hidden)
            } else if found.hasFailed {
                Button("后面的没有载入，点这里重试", action: loadMore).font(.subheadline).buttonStyle(.borderless).frame(maxWidth: .infinity, minHeight: 44).listRowSeparator(.hidden)
            } else if found.isWaiting { LoadMoreButton(action: loadMore).listRowSeparator(.hidden) }
        }
    }

    private func submit(_ value: String) {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        // 点联想词提交时键盘还在，会挡住半页结果，没选完的拼音过后还会顶掉搜索词
        UIApplication.shared.hideKeyboard()
        text = trimmed
        // 同一个词又搜一次，就是要新的结果
        if query == trimmed { attempt += 1 }
        query = trimmed
        guard app.settings.remembersSearches, !isLink(trimmed) else { return }
        Task {
            try? await app.core.rememberSearch(query: trimmed)
            history = (try? await app.core.searchHistory()) ?? history
        }
    }

    private func isLink(_ value: String) -> Bool {
        ["http://", "https://", ".com/", "youtu.be/", "b23.tv/", "163cn.tv/"].contains { value.localizedCaseInsensitiveContains($0) }
    }

    private func search() async {
        let wanted = wanted
        // 从歌单里退回来时搜的还是同一个，翻过的几页都留着
        guard found != wanted || query.isEmpty else { return }
        // 只是本地的歌变了，换上新的就行，不用先清空
        var known = found
        known?.library = wanted.library
        let isRefresh = known == wanted && !query.isEmpty
        if !isRefresh { found = nil }
        guard !query.isEmpty else {
            // 回到这个标签时本来就是空的，再清一次又要重算整页
            if case .ready(let found) = results, found.isEmpty, !found.hasMore, !found.hasFailed, !found.isLoadingMore { return }
            return results = .ready(PagedResults())
        }
        if !isRefresh { results = .loading }
        do {
            if isLink(query), let content = try await app.core.catalog.openLink(text: query) {
                guard !Task.isCancelled else { return }
                return open(content)
            }
            guard modSource?.canSearch != false else { return results = .ready(PagedResults()) }
            let page = try await fetch(page: 0, cursor: nil)
            guard !Task.isCancelled else { return }
            let first = PagedResults(page)
            withAnimation(Motion.gentle) { results = .ready(first) }
            found = wanted
            if isSelecting { selection.formIntersection(first.songs.map(\.key)) }
            if first.goesOn { loadMore() }
        } catch {
            guard !Task.isCancelled, !error.isCancellation else { return }
            withAnimation(Motion.gentle) { results = .failed(error.kind) }
        }
    }

    /// 链接是歌单、专辑、歌手就直接打开，是一首歌就列在结果里
    private func open(_ content: LinkContent) {
        if let page = content.collection {
            text = ""
            query = ""
            router.open(.collection(page))
        } else if let song = content.song {
            withAnimation(Motion.gentle) { results = .ready(PagedResults(SearchPage(songs: [song], collections: [], hasMore: false, cursor: nil, episodes: [:]))) }
        }
    }

    private func loadMore() {
        guard case .ready(var value) = results, let next = value.startNext() else { return }
        results = .ready(value)
        let asked = value.list
        Task {
            let answer: Result<SearchPage, any Error>
            do { answer = .success(try await fetch(page: next.page, cursor: next.cursor)) } catch { answer = .failure(error) }
            // 等结果期间可能已经换了关键词或平台，或者同样的词又从头搜了一遍
            guard case .ready(var value) = results, value.list == asked else { return }
            switch answer {
            case .success(let page): value.append(page)
            case .failure(let error): value.fail(error.kind)
            }
            results = .ready(value)
            if value.goesOn { loadMore() }
        }
    }

    private func fetch(page: Int32, cursor: String?) async throws -> SearchPage {
        if let modSource, let ownKind { return try await app.core.catalog.searchMods(sourceId: modSource.id, kindId: ownKind.id, keyword: query, cursor: cursor) }
        return try await app.core.catalog.search(platform: platform, keyword: query, kind: kinds.isEmpty ? .songs : kind, page: page, cursor: cursor, serverId: platform == .mod ? modSource?.id : server)
    }
}

struct Chip: View {
    let title: Text
    var art: ModArt?
    let isSelected: Bool
    /// 没选中时的底色
    var idle = AnyShapeStyle(.fill.tertiary)
    let action: () -> Void
    @Environment(\.onAccent) private var onAccent

    var body: some View {
        Button(action: action) {
            HStack(spacing: 7) {
                if let art { ModGlyph(art: art, size: 17) }
                title.lineLimit(1)
            }
                .font(.subheadline.weight(.medium))
                .padding(.horizontal, 15)
                .padding(.vertical, 8)
                .foregroundStyle(isSelected ? AnyShapeStyle(onAccent) : AnyShapeStyle(.primary))
                .background { Capsule().fill(isSelected ? AnyShapeStyle(.tint) : idle) }
                .contentShape(.capsule)
        }
        .buttonStyle(.pressable(0.94))
        .animation(Motion.snappy, value: isSelected)
        .haptic(.selection, trigger: isSelected) { _, new in new }
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}
