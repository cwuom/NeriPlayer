import NeriCore
import SwiftUI

/// 自建服务器的曲库：专辑、单曲、歌手、歌单、流派、电台和喜欢的
struct ServerPage: View {
    let id: String
    let name: String

    private enum Tab: String, CaseIterable {
        case albums, songs, artists, playlists, genres, radio, favorites

        var title: LocalizedStringKey {
            switch self {
            case .albums: "专辑"
            case .songs: "单曲"
            case .artists: "歌手"
            case .playlists: "歌单"
            case .genres: "流派"
            case .radio: "电台"
            case .favorites: "喜欢"
            }
        }

        var emptyText: LocalizedStringKey {
            switch self {
            case .radio: "这台服务器上还没有电台，管理员可以在服务器网页上添加"
            case .favorites: "在服务器上喜欢的内容会出现在这里"
            default: "服务器上还没有这类内容"
            }
        }
    }

    /// 喜欢的是哪一类
    private enum Liked: String { case songs, albums, artists }

    @Environment(AppModel.self) private var app
    @AppStorage("server.tab") private var tab = Tab.albums
    @AppStorage("server.albums.order") private var orderName = ServerAlbumOrder.newest.name
    @AppStorage("server.liked") private var liked = Liked.songs
    @State private var shuffles = 0
    @State private var refreshes = 0
    @State private var isNaming = false
    @Namespace private var zoom

    private var order: ServerAlbumOrder { ServerAlbumOrder.entries.first { $0.name == orderName } ?? .newest }

    var body: some View {
        ScrollView {
            tabs
            options
            PagedContent(id: "\(key)-\(refreshes)", zoom: zoom, emptyText: tab.emptyText) { page, _ in try await load(page) }
        }
        .buildsRowMenusAtRest()
        .refreshable { refreshes += 1 }
        .navigationTitle(name)
        .toolbarTitleDisplayMode(.inline)
        .toolbar {
            Button("随机播放", systemImage: "shuffle") {
                app.perform { try await app.player.play { try await app.core.catalog.serverRandomSongs(serverId: id) } }
            }
            Menu("更多", systemImage: "ellipsis") { menu }
        }
        .modifier(ModPlaylistNaming(isPresented: $isNaming, action: "创建") { app.servers.create($0, on: id) })
        .animation(Motion.gentle, value: tab)
    }

    /// 在这里改过歌单或喜欢以后，对应的那一页重新取
    private var key: String {
        switch tab {
        case .albums: "albums-\(orderName)-\(shuffles)"
        case .playlists: "playlists-\(app.servers.playlistEdits(on: id))"
        case .favorites: "liked-\(liked.rawValue)-\(app.servers.likeEdits(on: id))"
        default: tab.rawValue
        }
    }

    private var tabs: some View {
        ScrollViewReader { scroller in
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    ForEach(Tab.allCases, id: \.self) { item in Chip(title: Text(item.title), isSelected: item == tab) { tab = item }.id(item) }
                }
            }
            .contentMargins(.horizontal, 20, for: .scrollContent)
            .scrollIndicators(.hidden)
            // 折叠屏的时间在右边，按钮不要滑到它下面
            .clipped()
            // 上次停在后面的标签时，进来就能看到选中的是哪个
            .task {
                // 刚出现时还没排好版，这时滚动不起作用
                try? await Task.sleep(for: .milliseconds(60))
                scroller.scrollTo(tab, anchor: .center)
            }
            .onChange(of: tab) { _, tab in withAnimation(Motion.gentle) { scroller.scrollTo(tab, anchor: .center) } }
        }
        .padding(.top, 8)
    }

    @ViewBuilder
    private var options: some View {
        switch tab {
        case .albums:
            HStack {
                Menu {
                    Picker("排序", selection: $orderName) { ForEach(ServerAlbumOrder.entries, id: \.name) { Text($0.title).tag($0.name) } }
                } label: {
                    HStack(spacing: 5) {
                        Text(order.title)
                        Image(systemName: "chevron.up.chevron.down").font(.caption2.weight(.semibold))
                    }
                    .font(.subheadline.weight(.medium))
                    .contentShape(.rect)
                }
                Spacer()
                if order == .random { Button("换一批", systemImage: "arrow.clockwise") { shuffles += 1 }.font(.subheadline.weight(.medium)).labelStyle(.titleAndIcon).oneLine() }
            }
            .frame(minHeight: 34)
            .padding(.horizontal, 20)
            .padding(.top, 10)
        case .playlists:
            Button("新建歌单", systemImage: "plus") { isNaming = true }
                .font(.subheadline.weight(.medium))
                .frame(maxWidth: .infinity, minHeight: 34, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.top, 10)
        case .favorites:
            Picker("喜欢", selection: $liked) {
                Text("单曲").tag(Liked.songs)
                Text("专辑").tag(Liked.albums)
                Text("歌手").tag(Liked.artists)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 20)
            .padding(.top, 12)
            if liked == .songs { ServerLikesNotice().padding(.horizontal, 20).padding(.top, 12) }
        default: EmptyView()
        }
    }

    @ViewBuilder
    private var menu: some View {
        Section {
            Button("继续其他设备的播放", systemImage: "play.square.stack") { app.servers.continueQueue(from: id) }
            Button("把播放列表存到服务器", systemImage: "square.and.arrow.up.on.square") { app.servers.saveQueue(to: id) }
                .disabled(app.player.queue.isEmpty)
        }
        Button("新建歌单", systemImage: "plus") {
            tab = .playlists
            isNaming = true
        }
        Button("让服务器扫描新歌曲", systemImage: "arrow.trianglehead.2.clockwise") { app.servers.scan(id) }
    }

    private func load(_ page: Int32) async throws -> SearchPage {
        let catalog = app.core.catalog, servers = app.core.servers
        return switch tab {
        case .albums: try await catalog.serverAlbums(serverId: id, order: order, page: page)
        case .songs: try await catalog.serverSongs(serverId: id, page: page)
        case .artists: whole(try await catalog.serverArtists(serverId: id))
        case .playlists: whole(try await app.core.remotePlaylists(platform: .subsonic, serverId: id))
        case .genres: whole(try await servers.genres(serverId: id))
        case .radio: whole(try await servers.stations(serverId: id))
        case .favorites:
            switch liked {
            case .songs: whole(try await catalog.serverFavorites(serverId: id))
            case .albums: whole(try await servers.starredAlbums(serverId: id))
            case .artists: whole(try await servers.starredArtists(serverId: id))
            }
        }
    }

    private func whole(_ list: [CollectionRef]) -> SearchPage { SearchPage(songs: [], collections: list, hasMore: false, cursor: nil, episodes: [:]) }
    private func whole(_ list: [Song]) -> SearchPage { SearchPage(songs: list, collections: [], hasMore: false, cursor: nil, episodes: [:]) }
}

private extension ServerAlbumOrder {
    var title: LocalizedStringResource {
        switch self {
        case .recent: "最近播放"
        case .frequent: "常听"
        case .highest: "评分最高"
        case .random: "随机"
        case .alphabetical: "按名称"
        default: "最近添加"
        }
    }
}
