import NeriCore
import SwiftUI

struct RouteView: View {
    let route: Route
    let zoom: Namespace.ID

    var body: some View { page.pageBackdrop() }

    @ViewBuilder
    private var page: some View {
        switch route {
        case .collection(let ref) where ref.kind == .creatorItems: CreatorItemsPage(ref: ref, zoom: zoom)
        case .collection(let ref): CollectionPage(ref: ref, zoom: zoom).navigationTransition(.zoom(sourceID: ref.key, in: zoom))
        case .playlist(let id, let name): PlaylistPage(id: id, name: name)
        case .localSongs: LocalSongsPage()
        case .downloads: DownloadsPage()
        case .history: HistoryPage()
        case .server(let id, let name): ServerPage(id: id, name: name)
        case .shelf(let id): ShelfPage(id: id)
        case .youtubeHome: YouTubeHomePage(zoom: zoom)
        case .songs: SongsPage()
        case .group(let kind, let name, let artist, let key, let heard):
            if kind == .artist { LibraryArtistPage(name: name, includesHeard: heard) } else { LibraryAlbumPageView(key: key, name: name, artist: artist, includesHeard: heard) }
        case .folder(let path, let name): LibraryFolderPageView(path: path, name: name)
        case .hot(let monthly):
            FixedSongsPage(
                title: monthly ? String(localized: "本月热点") : String(localized: "本周热点"), symbol: "flame",
                emptyText: monthly ? "最近 30 天听了 30 分钟以上的歌会出现在这里" : "最近 7 天听了 10 分钟以上的歌会出现在这里"
            ) { try await $0.hotSongs(monthly: monthly).map(\.song) }
        case .listening: ListeningPage()
        case .mood(let mood, let range): MoodPage(mood: mood, range: range)
        case .sync: SyncPage()
        case .dislikes: DislikesPage()
        case .setting(let page): SettingsPageView(page: page)
        case .mod(let id): ModPage(id: id)
        case .modPage(let link): ModPageScreen(link: link)
        case .categories: CategoriesPage()
        case .category(let category): CategoryPage(category: category, zoom: zoom)
        case .similar(let song):
            FixedSongsPage(title: String(localized: "相似歌曲"), subtitle: song.title, symbol: "wand.and.stars", emptyText: "没有找到相似的歌") { try await $0.similarSongs(song: song) }
        }
    }
}
