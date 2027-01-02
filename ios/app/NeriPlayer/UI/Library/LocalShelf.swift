import NeriCore
import SwiftUI
import UniformTypeIdentifiers

extension LocalPlaylist {
    /// 两张系统歌单在数据里用固定的中文名，界面按当前语言显示
    var displayName: String {
        if isFavorites { return String(localized: "我喜欢的音乐") }
        if isLocalFiles { return String(localized: "本地文件") }
        return name
    }

    /// “本地文件”在数据里的固定编号
    static let favoritesId: Int64 = -1001
    static let filesId: Int64 = -1002

    var symbol: String { isFavorites ? "heart.fill" : isLocalFiles ? "folder" : "music.note.list" }
}

/// 媒体库的“本地”：本地歌单，以及按歌手、专辑、文件夹整理的歌
struct LocalShelf: View {
    private enum Section: String, CaseIterable { case playlists, artists, albums, folders }

    @Environment(AppModel.self) private var app
    @AppStorage("library.local.section") private var section = Section.playlists
    @AppStorage("library.artists.order") private var artistOrder = GroupOrder.count
    @AppStorage("library.albums.order") private var albumOrder = GroupOrder.recent
    @AppStorage("library.folders.order") private var folderOrder = GroupOrder.name
    @State private var index = Loadable<LibraryIndex>.loading
    @State private var artists: [LibraryGroup] = []
    @State private var albums: [LibraryGroup] = []
    @State private var folders: [LibraryFolder] = []
    @State private var filter = ""
    /// 正在找的时候，找到的歌手或专辑。连里面的歌名一起找，几千首放在主线程上会卡住打字
    @State private var found: [LibraryGroup]?
    /// 上次整理时曲库是哪一版。从歌手页退回来时没有变过，就不用再整理
    @State private var indexed: Int64?
    /// 整理好了还没排先后，等到要看时才排
    @State private var needsSorting = false

    private struct Wanted: Equatable { let revision: Int64; let isShown: Bool }
    private struct Search: Equatable { let section: Section; let words: String; let order: GroupOrder; let indexed: Int64? }

    var body: some View {
        VStack(spacing: 14) {
            Picker("分类", selection: $section) {
                Text("歌单").tag(Section.playlists)
                Text("歌手").tag(Section.artists)
                Text("专辑").tag(Section.albums)
                Text("文件夹").tag(Section.folders)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 20)
            switch section {
            case .playlists: LocalPlaylists()
            case .artists:
                tools(order: $artistOrder)
                groups(found ?? artists)
            case .albums:
                tools(order: $albumOrder)
                groups(found ?? albums)
            case .folders:
                tools(order: $folderOrder)
                folderRows
            }
        }
        .onChange(of: section) {
            (filter, found) = ("", nil)
            if needsSorting, section != .playlists { sort() }
        }
        .onChange(of: artistOrder) { withAnimation(Motion.gentle) { sort() } }
        .onChange(of: albumOrder) { withAnimation(Motion.gentle) { sort() } }
        .onChange(of: folderOrder) { withAnimation(Motion.gentle) { sort() } }
        .task(id: Wanted(revision: app.libraryRevision, isShown: section != .playlists)) { await prepare() }
        .task(id: Search(section: section, words: filter.trimmed, order: section == .artists ? artistOrder : albumOrder, indexed: indexed)) { await find() }
    }

    private func find() async {
        let words = filter.trimmed
        guard !words.isEmpty, section == .artists || section == .albums else { return found = nil }
        let all = section == .artists ? artists : albums
        guard let places = try? await TextSearchKt.filterGroups(query: words, groups: all.map { SearchGroup(names: $0.names, songs: $0.songTitles) }), !Task.isCancelled else { return }
        found = places.map { all[$0.intValue] }
    }

    /// 歌单那一栏用不到。等手上停下来再在后面整理，不和打开页面的动画抢，点过去时已经备好了
    private func prepare() async {
        let revision = app.libraryRevision, isShown = section != .playlists
        guard indexed != revision else { return }
        if !isShown { guard (try? await Task.sleep(for: .seconds(1.5))) != nil else { return } }
        do {
            let value = try await app.core.libraryIndex()
            guard !Task.isCancelled else { return }
            if isShown {
                withAnimation(Motion.gentle) {
                    index = .ready(value)
                    sort()
                }
            } else { (index, needsSorting) = (.ready(value), true) }
            indexed = revision
        } catch { if !error.isCancellation { index = .failed(error.kind) } }
    }

    /// 记下整理的是哪一版，正在搜的词才会在新的结果里重新找一遍
    private func retry() {
        app.perform {
            let revision = app.libraryRevision
            index = .ready(try await app.core.libraryIndex())
            sort()
            indexed = revision
        }
    }

    private func sort() {
        guard let value = index.value else { return }
        needsSorting = false
        artists = artistOrder.sort(value.artists)
        // 没有专辑信息的那一组不参与排序，始终垫在最后
        albums = albumOrder.sort(value.albums.filter { !$0.name.isEmpty }) + value.albums.filter(\.name.isEmpty)
        folders = folderOrder.sort(value.folders, name: \.name, count: \.songCount, addedAt: \.addedAt)
    }

    private func tools(order: Binding<GroupOrder>) -> some View {
        HStack(spacing: 10) {
            FilterField(text: $filter)
            Menu {
                Picker("排序", selection: order) { ForEach(section == .albums ? GroupOrder.allCases : GroupOrder.common) { Text($0.title).tag($0) } }
            } label: {
                Image(systemName: "arrow.up.arrow.down").font(.subheadline.weight(.semibold)).frame(width: 38, height: 38).background(Color(.tertiarySystemFill), in: .circle)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("排序")
        }
        .padding(.horizontal, 20)
    }

    @ViewBuilder
    private func placeholder(isEmpty: Bool, symbol: String) -> some View {
        switch index {
        case .loading: RowPlaceholder()
        case .failed(let kind): FailureView(kind: kind, retry: retry).padding(.top, 30)
        case .ready:
            if isEmpty, filter.isEmpty {
                ContentUnavailableView("媒体库还是空的", systemImage: symbol, description: Text("喜欢的歌、歌单里的歌、本地和下载的歌都会出现在这里")).padding(.top, 30)
            } else if isEmpty {
                ContentUnavailableView.search(text: filter).padding(.top, 30)
            }
        }
    }

    @ViewBuilder
    private func groups(_ list: [LibraryGroup]) -> some View {
        placeholder(isEmpty: list.isEmpty, symbol: section == .artists ? "music.microphone" : "square.stack")
        CoverGrid(items: list, id: \.identity) { group, side in
            let isArtist = group.kind == .artist
            NavigationLink(value: Route.group(kind: group.kind, name: group.name, artist: group.artist, key: group.key)) {
                VStack(alignment: isArtist ? .center : .leading, spacing: 7) {
                    CoverImage(reference: group.coverUrl, size: side, cornerRadius: isArtist ? side / 2 : 12, symbol: isArtist ? "music.microphone" : "square.stack")
                    VStack(alignment: isArtist ? .center : .leading, spacing: 2) {
                        Text(group.displayName).font(.footnote.weight(.medium))
                        Text(isArtist || group.name.isEmpty ? String(localized: "\(group.songCount) 首") : group.albumArtist).font(.caption).foregroundStyle(.secondary)
                    }
                    .lineLimit(1)
                }
                .frame(width: side, alignment: isArtist ? .center : .leading)
            }
            .buttonStyle(.pressable(0.96))
        }
    }

    /// 平时从共同的上一层开始往下点；搜索时把各层名字对得上的都列出来
    @ViewBuilder
    private var folderRows: some View {
        let root = index.value?.folderRoot, isSearching = !filter.trimmed.isEmpty
        let words = TextFilter(query: filter), shown = folders.filter { isSearching ? words.matches(texts: [$0.displayName]) : $0.parent == root && $0.path != root }
        placeholder(isEmpty: isSearching ? shown.isEmpty : root == nil, symbol: "folder")
        LazyVStack(spacing: 14) {
            if !isSearching, let top = folders.first(where: { $0.path == root }) {
                FolderRow(folder: top, title: top.path.isEmpty ? String(localized: "全部位置") : top.displayName)
            }
            ForEach(shown, id: \.path) { FolderRow(folder: $0, showsLocation: isSearching) }
        }
    }
}

extension LibraryGroup {
    /// 歌手没有编号，按名字归的组，名字不会重复
    var identity: String { key.isEmpty ? name : key }
    var displayName: String { kind == .album && name.isEmpty ? String(localized: "未知专辑") : name }
    /// 合辑没有统一的歌手
    var albumArtist: String { name.isEmpty || !artist.isEmpty ? artist : String(localized: "群星") }
    /// 看得见、搜得到的名字
    var names: [String] { kind == .artist ? [name] : [displayName, albumArtist] + (year > 0 ? ["\(year)"] : []) }
}

extension LibraryFolder {
    var displayName: String { path.isEmpty ? String(localized: "NeriPlayer 文件夹") : name }
    /// 根目录没有上一层
    var parent: String? { path.isEmpty ? nil : path.split(separator: "/").dropLast().joined(separator: "/") }
}

/// 一个文件夹，按住可以整个移出媒体库
struct FolderRow: View {
    let folder: LibraryFolder
    var title: String?
    var showsLocation = false
    @Environment(AppModel.self) private var app
    @State private var isRemoving = false

    var body: some View {
        let name = title ?? folder.displayName
        NavigationLink(value: Route.folder(path: folder.path, name: name)) {
            ShelfRow(covers: [folder.coverUrl].compactMap { $0 }, symbol: "folder.fill") {
                Text(name)
            } detail: {
                // 名字相同的文件夹要看得出在哪里
                if showsLocation, folder.path.contains("/") {
                    Text(verbatim: folder.path)
                } else if folder.folderCount > 0 {
                    Text("\(folder.songCount) 首 · \(folder.folderCount) 个文件夹")
                } else {
                    Text("\(folder.songCount) 首")
                }
            }
        }
        .buttonStyle(.plain)
        // 放在文件夹页的列表里时，系统会在外面再加一个箭头，被切掉一半
        .navigationLinkIndicatorVisibility(.hidden)
        .heldMenu(covers: [folder.coverUrl].compactMap { $0 }, symbol: "folder.fill", title: Text(verbatim: name), detail: Text("\(folder.songCount) 首")) {
            Button("从本地库移除", systemImage: "minus.circle", role: .destructive) { isRemoving = true }
        }
        .confirmationDialog("从本地库移除", isPresented: $isRemoving, titleVisibility: .visible) {
            Button("移除", role: .destructive) {
                app.perform { app.removeFromLibrary(try await app.core.libraryFolder(path: folder.path)?.allSongs ?? []) }
            }
        } message: { Text("「\(name)」里的 \(folder.songCount) 首歌曲会移出本地库，音频文件会保留在原来的位置。") }
    }
}

enum GroupOrder: String, CaseIterable, Identifiable {
    case count, recent, name, artist, year

    /// 歌手和文件夹没有歌手名和年份可排
    static let common = [GroupOrder.count, .recent, .name]

    var id: Self { self }

    var title: LocalizedStringKey {
        switch self {
        case .count: "歌曲最多在前"
        case .recent: "最近添加在前"
        case .name: "按名称"
        case .artist: "按歌手排序"
        case .year: "按发行年份排序"
        }
    }

    func sort(_ groups: [LibraryGroup]) -> [LibraryGroup] {
        switch self {
        case .count, .recent, .name: sort(groups, name: \.name, count: \.songCount, addedAt: \.addedAt)
        case .artist:
            // 合辑没有单一歌手，排在有歌手的专辑后面；同一位歌手的从早到晚
            groups.map { (item: $0, artist: $0.artist.isEmpty ? "\u{FFFF}" : $0.artist, year: $0.year == 0 ? .max : $0.year, name: $0.name) }.sorted { a, b in
                let order = a.artist.localizedStandardCompare(b.artist)
                if order != .orderedSame { return order == .orderedAscending }
                return a.year != b.year ? a.year < b.year : a.name.localizedStandardCompare(b.name) == .orderedAscending
            }.map(\.item)
        case .year: sort(groups, name: \.name, count: \.year, addedAt: \.addedAt)
        }
    }

    func sort<Item>(_ items: [Item], name: (Item) -> String, count: (Item) -> Int32, addedAt: (Item) -> Int64) -> [Item] {
        let keyed = items.map { (item: $0, name: name($0), value: self == .name ? 0 : self == .recent ? addedAt($0) : Int64(count($0))) }
        return keyed.sorted { $0.value != $1.value ? $0.value > $1.value : $0.name.localizedStandardCompare($1.name) == .orderedAscending }.map(\.item)
    }
}

/// 一行至少三格，屏幕越宽格数越多，格子大小跟着宽度走
struct CoverGrid<Item, ID: Hashable, Cell: View>: View {
    let items: [Item]
    let id: KeyPath<Item, ID>
    @ViewBuilder let cell: (Item, CGFloat) -> Cell
    @State private var width: CGFloat = 0

    var body: some View {
        let spacing: CGFloat = 14
        let columns = max(3, Int((width + spacing) / 150))
        let side = max(0, (width - spacing * CGFloat(columns - 1)) / CGFloat(columns))
        LazyVGrid(columns: Array(repeating: GridItem(.fixed(side), spacing: spacing, alignment: .top), count: columns), spacing: 18) {
            if width > 0 { ForEach(items, id: id) { cell($0, side) } }
        }
        .frame(maxWidth: .infinity)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .padding(.horizontal, 20)
    }
}

// MARK: 本地歌单

private struct LocalPlaylists: View {
    @Environment(AppModel.self) private var app
    @State private var name = ""
    @State private var isNaming = false
    @State private var isImporting = false
    @State private var edit = PlaylistEdit()
    @State private var isManaging = false
    @State private var showsHistory = false
    @State private var filter = ""
    /// 正在找的时候，找到的歌单
    @State private var found: [LocalPlaylist]?
    @State private var lyrics = LyricFinder()

    /// 里面的歌改了名时，歌单本身的数字可能都没变，所以也看曲库是哪一版
    private struct Search: Equatable { let words: String; let playlists: [LocalPlaylist]; let revision: Int64; let isOffline: Bool }

    var body: some View {
        VStack(spacing: 14) {
            // 和歌手、专辑、文件夹三栏放在同一个位置。一首歌都没有时没什么可找的
            if !filter.isEmpty || app.playlists.contains(where: { !$0.isSystem || $0.songCount > 0 }) { FilterField(text: $filter, prompt: "搜索歌单 / 歌曲 / 歌词").padding(.horizontal, 20) }
            if found == nil { tools }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 320), spacing: 0)], spacing: 14) {
                ForEach(found ?? app.playlists, id: \.id) { playlist in row(playlist) }
                if found == nil {
                    NavigationLink(value: Route.songs) {
                        ShelfRow(covers: [], symbol: "music.note") { Text("全部歌曲") } detail: { Text("喜欢、歌单、本地和下载合在一起") }
                    }
                    .buttonStyle(.plain)
                }
            }
            if let found { LyricShelfResults(finder: lyrics, hasPlaylists: !found.isEmpty) }
            if found?.isEmpty == true, lyrics.hasNothing(for: filter.trimmed) { ContentUnavailableView.search(text: filter).padding(.top, 30) }
        }
        .task(id: Search(words: filter.trimmed, playlists: app.playlists, revision: app.libraryRevision, isOffline: app.isOffline)) { await find() }
        .onDisappear { lyrics.pause() }
        .sheet(isPresented: $isManaging) { ManagePlaylistsSheet(playlists: app.playlists.filter { !$0.isSystem }) }
        .sheet(isPresented: $isImporting) { ImportSheet(app: app) }
        .sheet(isPresented: $showsHistory) { PlaylistHistorySheet() }
        .alert("新建歌单", isPresented: $isNaming) {
            TextField("最多 10 个字", text: $name)
            Button("取消", role: .cancel) {}
            Button("创建") {
                let title = name
                app.perform { _ = try await app.core.createPlaylist(name: title) }
            }
        }
        .modifier(PlaylistPrompts(edit: $edit))
    }

    private var tools: some View {
        HStack(spacing: 10) {
            ShelfButton("新建", symbol: "plus") {
                name = ""
                isNaming = true
            }
            .accessibilityLabel("新建歌单")
            ShelfButton("导入", symbol: "square.and.arrow.down") { isImporting = true }.accessibilityLabel("导入歌单")
            Menu {
                Button("管理歌单", systemImage: "checklist") { isManaging = true }.disabled(app.playlists.allSatisfy(\.isSystem))
                Button("歌单操作记录", systemImage: "clock.arrow.circlepath") { showsHistory = true }
            } label: { ShelfButtonLabel(title: "更多", symbol: "ellipsis") }
            .buttonStyle(.pressable(0.95))
        }
        .padding(.horizontal, 20)
    }

    /// 歌单名对得上的在前，只是里面有这首歌的在后
    private func find() async {
        let words = filter.trimmed, all = app.playlists
        guard !words.isEmpty else {
            lyrics.clear()
            return found = nil
        }
        guard let places = try? await app.core.findPlaylists(query: words, ids: all.map(\.kotlinId), names: all.map(\.displayName)), !Task.isCancelled else { return }
        found = places.map { all[$0.intValue] }
        lyrics.find(words, app: app, hasOthers: !places.isEmpty)
    }

    private func row(_ playlist: LocalPlaylist) -> some View {
        NavigationLink(value: playlist.isLocalFiles ? Route.localSongs : .playlist(id: playlist.id, name: playlist.displayName)) {
            ShelfRow(covers: playlist.covers, symbol: playlist.symbol) { Text(playlist.displayName) } detail: { Text("\(playlist.songCount) 首") }
        }
        .buttonStyle(.plain)
        .heldMenu(covers: playlist.covers, symbol: playlist.symbol, title: Text(verbatim: playlist.displayName), detail: Text("\(playlist.songCount) 首")) {
            Button("播放", systemImage: "play") { app.perform { try await app.player.play(playlist: playlist.id) { try await app.core.playlistSongs(id: playlist.id) } } }
            Button("随机播放", systemImage: "shuffle") { app.perform { try await app.player.play(isShuffled: true, playlist: playlist.id) { try await app.core.playlistSongs(id: playlist.id) } } }
            if !playlist.isSystem {
                Button("重命名", systemImage: "pencil") { edit.rename(playlist) }
                Button("选择多个…", systemImage: "checklist") { isManaging = true }
                Button("删除歌单", systemImage: "trash", role: .destructive) { edit.deleting = playlist }
            }
        }
    }
}

/// 正在改名或者等着确认删除的歌单
struct PlaylistEdit {
    var name = ""
    var renaming: LocalPlaylist?
    var deleting: LocalPlaylist?

    mutating func rename(_ playlist: LocalPlaylist) {
        name = playlist.name
        renaming = playlist
    }
}

/// 媒体库的列表和歌单页都能改名、删除，弹出来的是同一套
struct PlaylistPrompts: ViewModifier {
    @Binding var edit: PlaylistEdit
    var onDelete: () -> Void = {}
    @Environment(AppModel.self) private var app

    func body(content: Content) -> some View {
        content
            .alert("重命名歌单", isPresented: .init(get: { edit.renaming != nil }, set: { if !$0 { edit.renaming = nil } }), presenting: edit.renaming) { playlist in
                TextField("最多 10 个字", text: $edit.name)
                Button("取消", role: .cancel) {}
                Button("保存") {
                    let title = edit.name
                    app.perform { try await app.core.renamePlaylist(id: playlist.id, name: title) }
                }
            }
            .alert("删除歌单？", isPresented: .init(get: { edit.deleting != nil }, set: { if !$0 { edit.deleting = nil } }), presenting: edit.deleting) { playlist in
                Button("删除「\(playlist.name)」", role: .destructive) {
                    app.perform {
                        try await app.core.deletePlaylists(ids: [playlist.kotlinId])
                        onDelete()
                    }
                }
                Button("取消", role: .cancel) {}
            } message: { _ in Text("歌单里的歌和下载的文件不会被删除") }
    }
}

extension LocalPlaylist {
    var kotlinId: KotlinLong { KotlinLong(value: id) }
}

/// 拖动排序、一次删掉几张
private struct ManagePlaylistsSheet: View {
    @State var playlists: [LocalPlaylist]
    @State private var selection: Set<Int64> = []
    @State private var confirmsDelete = false
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(selection: $selection) {
                ForEach(playlists, id: \.id) { playlist in
                    HStack(spacing: 12) {
                        MosaicCover(covers: playlist.covers, size: 44, cornerRadius: 7)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(playlist.name)
                            Text("\(playlist.songCount) 首").font(.footnote).foregroundStyle(.secondary)
                        }
                        .lineLimit(1)
                    }
                }
                .onMove { source, target in
                    playlists.move(fromOffsets: source, toOffset: target)
                    let ids = playlists.map(\.kotlinId)
                    app.perform { try await app.core.reorderPlaylists(ids: ids) }
                }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle(selection.isEmpty ? String(localized: "管理歌单") : String(localized: "已选 \(selection.count) 张"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    let isAll = selection.count == playlists.count
                    Button(isAll ? "取消全选" : "全选") { selection = isAll ? [] : Set(playlists.map(\.id)) }
                }
                ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } }
                ToolbarItem(placement: .bottomBar) {
                    Button("删除", systemImage: "trash", role: .destructive) { confirmsDelete = true }.disabled(selection.isEmpty)
                        .confirmationDialog("删除 \(selection.count) 张歌单？", isPresented: $confirmsDelete, titleVisibility: .visible) {
                            Button("删除", role: .destructive) {
                                let ids = playlists.filter { selection.contains($0.id) }.map(\.kotlinId)
                                app.perform { try await app.core.deletePlaylists(ids: ids) }
                                withAnimation(Motion.gentle) { playlists.removeAll { selection.contains($0.id) } }
                                selection = []
                                if playlists.isEmpty { dismiss() }
                            }
                        } message: { Text("歌单里的歌和下载的文件不会被删除") }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}
