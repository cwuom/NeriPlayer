import NeriCore
import SwiftUI

/// 自建服务器的曲库：专辑、单曲、歌手、歌单和收藏
struct ServerPage: View {
    let id: String
    let name: String

    private enum Tab: String { case albums, songs, artists, playlists, favorites }

    @Environment(AppModel.self) private var app
    @AppStorage("server.tab") private var tab = Tab.albums
    @AppStorage("server.albums.order") private var orderName = ServerAlbumOrder.newest.name
    @State private var shuffles = 0
    @Namespace private var zoom

    private var order: ServerAlbumOrder { ServerAlbumOrder.entries.first { $0.name == orderName } ?? .newest }

    var body: some View {
        ScrollView {
            Picker("内容", selection: $tab) {
                Text("专辑").tag(Tab.albums)
                Text("单曲").tag(Tab.songs)
                Text("歌手").tag(Tab.artists)
                Text("歌单").tag(Tab.playlists)
                Text("收藏").tag(Tab.favorites)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 20)
            .padding(.top, 8)
            if tab == .albums { orders }
            PagedContent(id: "\(tab.rawValue)-\(tab == .albums ? orderName : "")-\(shuffles)", zoom: zoom, emptyText: "服务器上还没有这类内容") { page, _ in
                try await load(page)
            }
        }
        .navigationTitle(name)
        .toolbarTitleDisplayMode(.inline)
        .toolbar {
            Button("随机播放", systemImage: "shuffle") {
                app.perform { app.player.play(try await app.core.catalog.serverRandomSongs(serverId: id)) }
            }
        }
    }

    private var orders: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(ServerAlbumOrder.entries, id: \.name) { item in
                    Chip(title: Text(item.title), isSelected: item == order) {
                        // 已经在看随机的，再点一下换一批
                        if item == .random, item == order { shuffles += 1 } else { orderName = item.name }
                    }
                }
            }
        }
        .contentMargins(.horizontal, 20, for: .scrollContent)
        .scrollIndicators(.hidden)
        .padding(.top, 10)
    }

    private func load(_ page: Int32) async throws -> SearchPage {
        let catalog = app.core.catalog
        return switch tab {
        case .albums: try await catalog.serverAlbums(serverId: id, order: order, page: page)
        case .songs: try await catalog.serverSongs(serverId: id, page: page)
        case .artists: whole(try await catalog.serverArtists(serverId: id))
        case .playlists: whole(try await app.core.remotePlaylists(platform: .subsonic, serverId: id))
        case .favorites: SearchPage(songs: try await catalog.serverFavorites(serverId: id), collections: [], hasMore: false, cursor: nil)
        }
    }

    private func whole(_ list: [CollectionRef]) -> SearchPage { SearchPage(songs: [], collections: list, hasMore: false, cursor: nil) }
}

private extension ServerAlbumOrder {
    var title: LocalizedStringResource {
        switch self {
        case .recent: "最近播放"
        case .frequent: "常听"
        case .random: "随机"
        case .alphabetical: "按名称"
        default: "最近添加"
        }
    }
}
