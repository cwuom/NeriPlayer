import NeriCore
import SwiftUI

/// 本地歌单，以及“我喜欢的音乐”
struct PlaylistPage: View {
    let id: Int64
    let name: String
    @Environment(AppModel.self) private var app
    @State private var songs = Loadable<[Song]>.loading
    @State private var order: LocalPlaylistSortOrder?
    @State private var panel: Panel?
    @Environment(Router.self) private var router
    @State private var edit = PlaylistEdit()
    @State private var attempt = 0
    @Environment(\.dismiss) private var dismiss

    private enum Panel: Identifiable {
        case sort, history, netease
        var id: Self { self }
    }

    var body: some View {
        let playlist = app.playlists.first { $0.id == id }
        TrackListPage(
            header: .init(
                title: playlist?.displayName ?? name, covers: songs.value.map { Array(distinctCovers($0).prefix(1)) } ?? playlist?.covers ?? [],
                symbol: playlist?.symbol ?? "music.note.list", playCount: playlist?.playCount
            ),
            content: songs, playlist: id, emptyText: playlist?.isFavorites == true ? "点亮歌曲的爱心，它就会出现在这里" : "找到喜欢的歌，在它的菜单里选“添加到歌单”",
            emptyAction: .init(title: "去找歌", symbol: "magnifyingglass") { router.findSongs() },
            retry: { attempt += 1 },
            editing: .init(
                move: { keys in
                    let byKey = Dictionary((songs.value ?? []).map { ($0.key, $0) }) { first, _ in first }
                    songs = .ready(keys.compactMap { byKey[$0] })
                    app.perform { try await app.core.reorderPlaylist(id: id, keys: keys) }
                },
                insert: { keys, position in
                    app.perform {
                        try await app.core.organizer.move(playlistId: id, keys: keys, position: Int32(position))
                        app.show("已移动到第 \(position) 位", symbol: "arrow.up.and.down.text.horizontal")
                    }
                },
                remove: { removed in
                    let keys = Set(removed.songs.map(\.key))
                    withAnimation(Motion.gentle) { songs = songs.map { $0.filter { !keys.contains($0.key) } } }
                    app.perform { try await app.core.removeFromPlaylist(id: id, keys: Array(keys)) }
                    removed.done()
                }
            ),
            sorting: .init(label: order.flatMap { $0.isDefault ? nil : String(localized: $0.field.displayName) }, isDescending: order?.descending ?? false) { panel = .sort }
        ) {
            Button("操作记录", systemImage: "clock.arrow.circlepath") { panel = .history }
            if app.accounts.netease != nil { Button("同步到网易云歌单…", systemImage: "icloud.and.arrow.up") { panel = .netease } }
            if let playlist, !playlist.isSystem {
                Section {
                    Button("重命名", systemImage: "pencil") { edit.rename(playlist) }
                    Button("删除歌单", systemImage: "trash", role: .destructive) { edit.deleting = playlist }
                }
            }
        }
        .modifier(PlaylistPrompts(edit: $edit) { dismiss() })
        .sheet(item: $panel) { panel in
            switch panel {
            case .sort: SortSheet(playlistId: id, order: order ?? LocalPlaylistSortOrder(field: .custom, descending: false))
            case .history: PlaylistHistorySheet(playlistId: id)
            case .netease: NeteaseCopySheet(songs: songs.value ?? [])
            }
        }
        .task(id: "\(app.revision(for: order))-\(attempt)") {
            do {
                order = try await app.core.organizer.order(playlistId: id)
                let list = try await app.core.playlistSongs(id: id)
                guard list != songs.value else { return }
                withAnimation(Motion.gentle) { songs = .ready(list) }
            } catch { if !error.isCancellation { songs = .failed(error.kind) } }
        }
        .task(id: playlist?.id) {
            // 记下打开过，首页“继续播放”按这个排
            if let playlist, playlist.songCount > 0 { try? await app.core.recordOpen(playlist: playlist) }
        }
    }
}

struct LocalSongsPage: View {
    @Environment(AppModel.self) private var app
    @State private var songs = Loadable<[Song]>.loading
    @State private var order: LocalPlaylistSortOrder?
    @State private var hidden = 0
    @State private var isSorting = false
    @State private var isImporting = false
    /// 列出这些歌时各个位置上的文件。问要不要删的时候可能又扫过一遍，要按用户看到的那份删
    @State private var stamps: [String: String] = [:]
    @State private var deleting: Removal?
    @State private var deletingStamps: [String: String] = [:]
    @State private var attempt = 0

    var body: some View {
        let playlist = app.playlists.first(where: \.isLocalFiles), asking = deleting?.songs ?? []
        TrackListPage(
            header: .init(title: String(localized: "本地文件"), subtitle: status, covers: playlist?.covers ?? [], symbol: "folder", playCount: playlist?.playCount),
            content: songs, playlist: playlist?.id ?? 0, emptyText: "从“文件”里选音乐，或者把歌拷到 NeriPlayer 文件夹",
            emptyAction: .init(title: "导入音乐", symbol: "plus") { isImporting = true },
            retry: {
                attempt += 1
                rescan()
            },
            editing: .init(removeTitle: "移除", remove: { (deleting, deletingStamps) = ($0, stamps) }),
            sorting: .init(label: order.flatMap { $0.isDefault ? nil : String(localized: $0.field.displayName) }, isDescending: order?.descending ?? false) { isSorting = true }
        ) {
            Button("重新扫描", systemImage: "arrow.clockwise") { rescan() }.disabled(app.local.isScanning)
            if hidden > 0 {
                Button("恢复移除的 \(hidden) 首", systemImage: "arrow.uturn.backward") {
                    app.perform {
                        try await app.core.restoreHiddenFiles()
                        try await app.local.scan()
                    }
                }
            }
        }
        .sheet(isPresented: $isSorting) { SortSheet(playlistId: LocalPlaylist.filesId, canOrganize: false, order: order ?? LocalPlaylistSortOrder(field: .custom, descending: false)) }
        .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("导入", systemImage: "plus") { isImporting = true } } }
        .refreshable { _ = try? await app.local.scan() }
        .fileImporter(isPresented: $isImporting, allowedContentTypes: LocalLibrary.importTypes, allowsMultipleSelection: true) { result in
            switch result {
            case .success(let urls):
                app.perform {
                    let count = try await app.local.importFiles(urls).added
                    app.show("导入了 \(count) 首")
                }
            case .failure(let error): app.report(error)
            }
        }
        .alert(asking.count > 1 ? "怎么处理这 \(asking.count) 首？" : "怎么处理《\(asking.first?.title ?? "")》？", isPresented: .init(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), presenting: deleting) { removal in
            Button("只从列表里移除") { app.removeFromLibrary(removal.songs, done: removal.done) }
            Button("删除文件", role: .destructive) {
                app.perform { [seen = deletingStamps] in
                    try await app.local.delete(removal.songs, seen: seen)
                    removal.done()
                }
            }
            Button("取消", role: .cancel) {}
        } message: { _ in Text("移除后文件还在，随时可以恢复；删除文件后不能恢复。") }
        .task(id: "\(app.revision(for: order))-\(attempt)") {
            do {
                order = try await app.core.organizer.order(playlistId: LocalPlaylist.filesId)
                hidden = try await app.core.hiddenFileCount().intValue
                // 先读这个：中间又扫过的话顶多不让删，不会把新文件当成旧的
                let seen = try await app.core.localFileStamps()
                let list = try await app.core.playlistSongs(id: LocalPlaylist.filesId)
                stamps = seen
                withAnimation(Motion.gentle) { songs = .ready(list) }
            } catch { if !error.isCancellation { songs = .failed(error.kind) } }
        }
    }

    private var status: String {
        if let progress = app.local.importing { return String(localized: "正在导入 \(progress.done)/\(progress.total)") }
        return app.local.isScanning ? String(localized: "正在扫描…") : ""
    }

    private func rescan() {
        app.perform {
            let count = try await app.local.scan()
            app.show(count > 0 ? "更新了 \(count) 首" : "没有新的歌")
        }
    }
}

/// 一次取来就不再变的列表：热点、相似歌曲
struct FixedSongsPage: View {
    let title: String
    var subtitle = ""
    var symbol = "music.note.list"
    var emptyText: LocalizedStringKey = "这里还没有歌"
    var emptyAction: TrackListPage<EmptyView, EmptyView>.EmptyAction?
    /// 这些歌是按听了多少挑出来的
    var followsPlays = false
    let load: @Sendable (MusicCore) async throws -> [Song]
    @Environment(AppModel.self) private var app
    @State private var songs = Loadable<[Song]>.loading
    @State private var attempt = 0

    var body: some View {
        TrackListPage(
            header: .init(title: title, subtitle: subtitle, covers: distinctCovers(songs.value ?? []), symbol: symbol),
            content: songs, emptyText: emptyText, emptyAction: emptyAction, retry: { attempt += 1 }
        )
        .task(id: "\(followsPlays ? app.activityRevision : app.libraryRevision)-\(attempt)") {
            do {
                let list = try await load(app.core)
                guard list != songs.value else { return }
                withAnimation(Motion.gentle) { songs = .ready(list) }
            } catch { if !error.isCancellation { songs = .failed(error.kind) } }
        }
    }
}

/// 喜欢、歌单、本地和下载合在一起的全部歌曲
struct SongsPage: View {
    @Environment(Router.self) private var router

    var body: some View {
        FixedSongsPage(
            title: String(localized: "全部歌曲"), symbol: "music.note", emptyText: "喜欢的歌、歌单里的歌、本地和下载的歌都会出现在这里",
            emptyAction: .init(title: "去找歌", symbol: "magnifyingglass") { router.findSongs() }
        ) {
            try await $0.libraryIndex().songs
        }
    }
}

/// 某位歌手在媒体库里的歌
struct LibraryArtistPage: View {
    let name: String
    let includesHeard: Bool
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @State private var detail = Loadable<CollectionDetail>.loading

    var body: some View {
        TrackListPage(
            header: .init(
                title: name, subtitle: includesHeard ? String(localized: "收藏和听过的歌") : String(localized: "媒体库里的歌"),
                covers: Array(distinctCovers(detail.value?.songs ?? []).prefix(1)), symbol: "music.microphone", isRound: true
            ),
            content: detail.map(\.songs), retry: { Task { await load() } },
            spot: ModSpot(bar: .artist, about: ModAbout.companion.localArtist(name: name, songCount: Int32(detail.value?.songs.count ?? 0)))
        )
        .toolbar {
            if let page = detail.value?.ref, page.platform != .local {
                Button("歌手主页", systemImage: "music.microphone") { router.open(.collection(page)) }
            }
        }
        .task(id: includesHeard ? app.activityRevision : app.libraryRevision) { await load() }
    }

    private func load() async {
        do {
            let value = try await app.core.libraryArtist(name: name, includesHeard: includesHeard)
            withAnimation(Motion.gentle) { detail = .ready(value) }
        } catch { if !error.isCancellation { detail = .failed(error.kind) } }
    }
}

/// 媒体库里的一张专辑，按碟和曲目号排好
struct LibraryAlbumPageView: View {
    let key: String
    let name: String
    let artist: String
    let includesHeard: Bool
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @State private var album = Loadable<LibraryAlbumPage>.loading

    var body: some View {
        let songs = album.value?.songs ?? []
        TrackListPage(
            header: .init(
                title: name.isEmpty ? String(localized: "未知专辑") : name, subtitle: subtitle,
                covers: Array(distinctCovers(songs).prefix(1)), symbol: "square.stack"
            ),
            content: album.map(\.songs), showsCovers: name.isEmpty, discs: (album.value?.discs ?? []).map(\.intValue), retry: { Task { await load() } },
            spot: ModSpot(bar: .album, about: ModAbout.companion.localAlbum(key: key, title: name, artist: artist, songCount: Int32(songs.count)))
        ) {
            LocalRemovalButton(songs: songs)
        }
        .toolbar {
            if let page = app.core.albumPage(songs: songs, name: name) {
                Button("完整专辑", systemImage: "square.stack") { router.open(.collection(page)) }
            }
        }
        .task(id: includesHeard ? app.activityRevision : app.libraryRevision) { await load() }
    }

    private var subtitle: String {
        let owner = artist.isEmpty && !name.isEmpty ? String(localized: "群星") : artist, year = album.value?.year ?? 0
        return [owner, year > 0 ? String(year) : ""].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    private func load() async {
        do {
            let value = try await app.core.libraryAlbum(key: key, name: name, artist: artist, includesHeard: includesHeard)
            withAnimation(Motion.gentle) { album = .ready(value) }
        } catch { if !error.isCancellation { album = .failed(error.kind) } }
    }
}

/// 一个文件夹：先是下一层的文件夹，再是直接放在这里的歌。播放和批量操作只管这里的歌
struct LibraryFolderPageView: View {
    let path: String
    let name: String
    @Environment(AppModel.self) private var app
    @State private var page = Loadable<LibraryFolderPage?>.loading
    /// 连子文件夹一起列出来
    @State private var showsAll = false

    var body: some View {
        let folder = page.value ?? nil, songs = (showsAll ? folder?.allSongs : folder?.songs) ?? []
        let folders = showsAll ? [] : (folder?.folders ?? []).sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        TrackListPage(
            header: .init(title: name, subtitle: path.contains("/") ? path : "", covers: distinctCovers(folder?.allSongs ?? []), symbol: "folder.fill"),
            content: page.map { _ in songs },
            choice: folder?.folders.isEmpty == false ? .init(title: "歌曲", first: "按文件夹", second: "全部歌曲", isSecond: $showsAll.animation(Motion.gentle)) : nil,
            emptyText: folders.isEmpty ? "这个文件夹里已经没有本地歌曲了" : nil,
            retry: { Task { await load() } }
        ) {
            LocalRemovalButton(songs: folder?.allSongs ?? [])
        } extra: {
            ForEach(folders, id: \.path) { item in
                FolderRow(folder: item).listRowInsets(.init(top: 7, leading: 0, bottom: 7, trailing: 0)).selectionDisabled()
            }
        }
        .task(id: app.libraryRevision) { await load() }
    }

    private func load() async {
        do {
            let value = try await app.core.libraryFolder(path: path)
            withAnimation(Motion.gentle) { page = .ready(value) }
        } catch { if !error.isCancellation { page = .failed(error.kind) } }
    }
}

/// “更多”菜单里把整张专辑或整个文件夹移出媒体库；只有自己导入的文件能移
private struct LocalRemovalButton: View {
    let songs: [Song]
    @Environment(AppModel.self) private var app

    var body: some View {
        if songs.contains(where: { $0.relativePath != nil }) {
            // 菜单里弹不出确认框；移除不动文件，提示上就能撤销
            Button("从本地库移除", systemImage: "minus.circle", role: .destructive) { app.removeFromLibrary(songs) }
        }
    }
}

/// 空格隔开的每个词都要出现，不分大小写和音调
func matches(_ text: String, _ filter: String) -> Bool {
    let words = filter.split(separator: " ")
    return words.allSatisfy { text.localizedStandardContains($0) }
}

struct HistoryPage: View {
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @State private var songs = Loadable<[Song]>.loading
    @State private var counts: [String: String] = [:]
    @State private var byCount = false
    @State private var confirmsClear = false

    var body: some View {
        TrackListPage(
            header: .init(title: String(localized: "最近播放"), covers: distinctCovers(songs.value ?? []), symbol: "clock"),
            content: songs, choice: .init(title: "排序", first: "最近播放", second: "播放最多", isSecond: $byCount), emptyText: "听满十秒的歌会记在这里",
            emptyAction: .init(title: "去找歌", symbol: "magnifyingglass") { router.findSongs() }, details: byCount ? counts : [:], retry: { Task { await load() } },
            editing: .init(removeTitle: "移除记录", remove: { removed in
                app.perform {
                    try await app.core.removeFromHistory(keys: removed.songs.map(\.key))
                    removed.done()
                }
            })
        ) {
            Button("清空播放记录", systemImage: "trash", role: .destructive) { confirmsClear = true }
        } extra: { EmptyView() }
        .alert("清空播放记录？", isPresented: $confirmsClear) {
            Button("清空", role: .destructive) { app.perform { try await app.core.clearHistory() } }
            Button("取消", role: .cancel) {}
        }
        .task(id: "\(app.activityRevision)-\(byCount)") { await load() }
    }

    private func load() async {
        do {
            let list = try await byCount ? app.core.mostPlayed(limit: 500) : app.core.recentlyPlayed(limit: 500)
            guard !Task.isCancelled else { return }
            counts = Dictionary(list.map { ($0.song.key, String(localized: "\($0.playCount) 次 · \($0.song.artist)")) }) { first, _ in first }
            withAnimation(Motion.gentle) { songs = .ready(list.map(\.song)) }
        } catch { if !error.isCancellation { songs = .failed(error.kind) } }
    }
}

/// 选一个歌单把歌放进去，也能当场新建
struct AddToPlaylistSheet: View {
    let songs: [Song]
    var onAdded: () -> Void = {}
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var isNaming = false
    @State private var name = ""
    @State private var remote = Loadable<[CollectionRef]>.loading
    @State private var attempt = 0
    @State private var place = Place.local

    /// 歌单在哪里。模组的写来源的标识
    private enum Place: Hashable { case local, netease, server(String), mod(String) }

    private var places: [Place] {
        let canCopy = app.accounts.netease != nil && songs.contains(where: \.fitsNeteasePlaylist)
        let servers = app.accounts.servers.filter { server in songs.contains { $0.serverId == server.id && !$0.isStation } }
        return [.local] + (canCopy ? [.netease] : []) + servers.map { .server($0.id) } + app.mods.sources.filter(\.canAdd).map { .mod($0.id) }
    }

    /// 换了账号也要重新取
    private var remoteKey: String {
        switch place {
        case .local: ""
        case .netease: "netease-\(attempt)"
        case .server(let id): "\(id)-\(attempt)"
        case .mod(let id): "\(app.mods.source(id)?.accountKey ?? id)-\(attempt)"
        }
    }

    var body: some View {
        NavigationStack {
            List {
                if places.count > 1 { placeChips }
                switch place {
                case .local: local
                case .netease:
                    NeteaseTargets(songs: songs, playlists: remote, retry: { attempt += 1 }) { target in
                        app.copyToNetease(songs, target: target, done: onAdded)
                        dismiss()
                    }
                case .server(let id):
                    let own = songs.filter { $0.serverId == id && !$0.isStation }
                    ServerPlaylistTargets(playlists: remote, skipped: songs.count - own.count, retry: { attempt += 1 }) { name in
                        app.servers.create(name, with: own, on: id, done: onAdded)
                        dismiss()
                    } choose: { target in
                        app.servers.add(own, to: target, done: onAdded)
                        dismiss()
                    }
                case .mod(let id):
                    if let source = app.mods.source(id) {
                        ModPlaylistTargets(source: source, playlists: remote, retry: { attempt += 1 }) { target, name in
                            app.mods.add(songs, to: target, or: name, in: source, done: onAdded)
                            dismiss()
                        }
                    }
                }
            }
            .listStyle(.plain)
            .task(id: remoteKey) { await loadRemote() }
            .navigationTitle(songs.count == 1 ? "添加到歌单" : "添加 \(songs.count) 首到歌单")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
            .alert("新建歌单", isPresented: $isNaming) {
                TextField("最多 10 个字", text: $name)
                Button("取消", role: .cancel) {}
                Button("创建并添加") {
                    let wanted = name
                    // 太长、重名、没填都由核心换成能用的名字，选好的歌不会白选
                    app.perform {
                        let title = try await app.core.savePlaylist(name: wanted, songs: songs)
                        app.show("已添加到「\(title)」")
                        onAdded()
                    }
                    dismiss()
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private var placeChips: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(places, id: \.self) { item in Chip(title: title(item), isSelected: item == place) { withAnimation(Motion.gentle) { place = item } } }
            }
        }
        .contentMargins(.horizontal, 20, for: .scrollContent)
        .scrollIndicators(.hidden)
        .listRowInsets(.init(top: 4, leading: 0, bottom: 10, trailing: 0))
        .listRowSeparator(.hidden)
    }

    private func title(_ place: Place) -> Text {
        switch place {
        case .local: Text("本地歌单")
        case .netease: Text("网易云歌单")
        case .server(let id): Text("\(app.accounts.servers.first { $0.id == id }?.name ?? "") 上的歌单")
        case .mod(let id): Text(verbatim: app.mods.source(id)?.title ?? "")
        }
    }

    private func loadRemote() async {
        guard place != .local else { return }
        remote = .loading
        do {
            let list = switch place {
            case .mod(let id): try await app.core.remotePlaylists(platform: .mod, serverId: id).filter(\.isEditable)
            case .server(let id): try await app.core.servers.ownPlaylists(serverId: id)
            default: try await app.core.likes.ownPlaylists()
            }
            if !Task.isCancelled { remote = .ready(list) }
        } catch { if !error.isCancellation, !Task.isCancelled { remote = .failed(error.kind) } }
    }

    @ViewBuilder
    private var local: some View {
        Button {
            name = ""
            isNaming = true
        } label: { Label("新建歌单", systemImage: "plus.circle.fill") }
        ForEach(app.playlists.filter { !$0.isLocalFiles }, id: \.id) { playlist in
            Button {
                app.add(songs, to: playlist, done: onAdded)
                dismiss()
            } label: {
                HStack(spacing: 14) {
                    MosaicCover(covers: playlist.covers, size: 50, cornerRadius: 8, symbol: playlist.symbol)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(playlist.displayName)
                        Text("\(playlist.songCount) 首").font(.subheadline).foregroundStyle(.secondary)
                    }
                    .lineLimit(1)
                }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(.rect)
            }
            .buttonStyle(.plain)
        }
    }
}
