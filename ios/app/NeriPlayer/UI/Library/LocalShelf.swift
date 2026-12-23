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
                groups(artists.filter { matches($0.name, filter) })
            case .albums:
                tools(order: $albumOrder)
                groups(albums.filter { matches($0.name + " " + $0.artist, filter) })
            case .folders:
                tools(order: $folderOrder)
                folderRows(folders.filter { matches($0.path, filter) })
            }
        }
        .onChange(of: section) { filter = "" }
        .onChange(of: artistOrder) { withAnimation(Motion.gentle) { sort() } }
        .onChange(of: albumOrder) { withAnimation(Motion.gentle) { sort() } }
        .onChange(of: folderOrder) { withAnimation(Motion.gentle) { sort() } }
        .task(id: app.libraryRevision) {
            do {
                let value = try await app.core.libraryIndex()
                withAnimation(Motion.gentle) {
                    index = .ready(value)
                    sort()
                }
            } catch { if !error.isCancellation { index = .failed(error.kind) } }
        }
    }

    private func sort() {
        guard let value = index.value else { return }
        artists = artistOrder.sort(value.artists, name: \.name, count: \.songCount, addedAt: \.addedAt)
        albums = albumOrder.sort(value.albums, name: \.name, count: \.songCount, addedAt: \.addedAt)
        folders = folderOrder.sort(value.folders, name: \.path, count: \.songCount, addedAt: \.addedAt)
    }

    private func tools(order: Binding<GroupOrder>) -> some View {
        HStack(spacing: 10) {
            FilterField(text: $filter)
            Menu {
                Picker("排序", selection: order) { ForEach(GroupOrder.allCases) { Text($0.title).tag($0) } }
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
        case .failed(let kind): FailureView(kind: kind) { app.perform { index = .ready(try await app.core.libraryIndex()); sort() } }.padding(.top, 30)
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
        CoverGrid(items: list, id: \.self) { group, side in
            let isArtist = group.kind == .artist
            NavigationLink(value: Route.group(kind: group.kind, name: group.name, artist: group.artist)) {
                VStack(alignment: isArtist ? .center : .leading, spacing: 7) {
                    CoverImage(reference: group.coverUrl, size: side, cornerRadius: isArtist ? side / 2 : 12, symbol: isArtist ? "music.microphone" : "square.stack")
                    VStack(alignment: isArtist ? .center : .leading, spacing: 2) {
                        Text(group.name).font(.footnote.weight(.medium))
                        Text(isArtist ? String(localized: "\(group.songCount) 首") : group.artist).font(.caption).foregroundStyle(.secondary)
                    }
                    .lineLimit(1)
                }
                .frame(width: side, alignment: isArtist ? .center : .leading)
            }
            .buttonStyle(.pressable(0.96))
        }
    }

    @ViewBuilder
    private func folderRows(_ list: [LibraryFolder]) -> some View {
        placeholder(isEmpty: list.isEmpty, symbol: "folder")
        LazyVStack(spacing: 14) {
            ForEach(list, id: \.path) { folder in
                let name = folder.path.isEmpty ? String(localized: "NeriPlayer 文件夹") : folder.name
                NavigationLink(value: Route.folder(path: folder.path, name: name)) {
                    ShelfRow(covers: [folder.coverUrl].compactMap { $0 }, symbol: "folder.fill") {
                        Text(name)
                    } detail: {
                        // 名字相同的文件夹要看得出在哪里
                        if folder.path.contains("/") { Text(verbatim: folder.path) } else { Text("\(folder.songCount) 首") }
                    }
                }
                .buttonStyle(.plain)
            }
        }
    }
}

enum GroupOrder: String, CaseIterable, Identifiable {
    case count, recent, name

    var id: Self { self }

    var title: LocalizedStringKey {
        switch self {
        case .count: "歌曲最多在前"
        case .recent: "最近添加在前"
        case .name: "按名称"
        }
    }

    func sort<Item>(_ items: [Item], name: (Item) -> String, count: (Item) -> Int32, addedAt: (Item) -> Int64) -> [Item] {
        let keyed = items.map { (item: $0, name: name($0), value: self == .count ? Int64(count($0)) : self == .recent ? addedAt($0) : 0) }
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
    @State private var renaming: LocalPlaylist?
    @State private var deleting: LocalPlaylist?
    @State private var isManaging = false
    @State private var showsHistory = false

    var body: some View {
        VStack(spacing: 14) {
            HStack(spacing: 10) {
                ShelfButton("新建歌单", symbol: "plus") {
                    name = ""
                    isNaming = true
                }
                ShelfButton("导入歌单", symbol: "square.and.arrow.down") { isImporting = true }
                Menu {
                    Button("管理歌单", systemImage: "checklist") { isManaging = true }.disabled(app.playlists.allSatisfy(\.isSystem))
                    Button("歌单操作记录", systemImage: "clock.arrow.circlepath") { showsHistory = true }
                } label: { ShelfButtonLabel(title: "更多", symbol: "ellipsis") }
                .buttonStyle(.pressable(0.95))
            }
            .padding(.horizontal, 20)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 320), spacing: 0)], spacing: 14) {
                ForEach(app.playlists, id: \.id) { playlist in row(playlist) }
                NavigationLink(value: Route.songs) {
                    ShelfRow(covers: [], symbol: "music.note") { Text("全部歌曲") } detail: { Text("喜欢、歌单、本地和下载合在一起") }
                }
                .buttonStyle(.plain)
            }
        }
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
            .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
        }
        .alert("重命名歌单", isPresented: .init(get: { renaming != nil }, set: { if !$0 { renaming = nil } }), presenting: renaming) { playlist in
            TextField("最多 10 个字", text: $name)
            Button("取消", role: .cancel) {}
            Button("保存") {
                let title = name
                app.perform { try await app.core.renamePlaylist(id: playlist.id, name: title) }
            }
        }
        .confirmationDialog("删除歌单？", isPresented: .init(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), titleVisibility: .visible, presenting: deleting) { playlist in
            Button("删除「\(playlist.name)」", role: .destructive) { app.perform { try await app.core.deletePlaylists(ids: [playlist.kotlinId]) } }
        } message: { _ in Text("歌单里的歌和下载的文件不会被删除") }
    }

    private func row(_ playlist: LocalPlaylist) -> some View {
        NavigationLink(value: playlist.isLocalFiles ? Route.localSongs : .playlist(id: playlist.id, name: playlist.displayName)) {
            ShelfRow(covers: playlist.covers, symbol: playlist.symbol) { Text(playlist.displayName) } detail: { Text("\(playlist.songCount) 首") }
        }
        .buttonStyle(.plain)
        .contextMenu {
            Button("播放", systemImage: "play") { app.perform { app.player.play(try await app.core.playlistSongs(id: playlist.id), playlist: playlist.id) } }
            Button("随机播放", systemImage: "shuffle") { app.perform { app.player.shuffle(try await app.core.playlistSongs(id: playlist.id), playlist: playlist.id) } }
            if !playlist.isSystem {
                Button("重命名", systemImage: "pencil") {
                    name = playlist.name
                    renaming = playlist
                }
                Button("选择多个…", systemImage: "checklist") { isManaging = true }
                Button("删除歌单", systemImage: "trash", role: .destructive) { deleting = playlist }
            }
        }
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
                }
            }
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
        .presentationDetents([.medium, .large])
    }
}
