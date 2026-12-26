import NeriCore
import Observation
import SwiftUI

/// 主页各排内容的状态。先亮出上次存下的，新的到了再换；同一排同时只请求一次
@Observable
final class HomeModel {
    private var shelves: [ShelfId: Loadable<Shelf>] = [:]
    /// 模组整理过的样子，回答之前先照原样显示
    private var arranged: [ShelfId: Shelf] = [:]
    private var arranging: Int32 = 0
    @ObservationIgnored private var tokens: [ShelfId: String] = [:]
    @ObservationIgnored private var running: [ShelfId: Task<Void, Never>] = [:]

    func state(_ id: ShelfId) -> Loadable<Shelf> {
        let own = shelves[id] ?? .loading
        guard own.value != nil, let shelf = arranged[id] else { return own }
        return .ready(shelf)
    }

    func failure(_ id: ShelfId) -> ErrorKind? { if case .failed(let kind) = shelves[id] { kind } else { nil } }

    /// 没取到的几排一起重试
    func retry(token: String, from core: MusicCore) {
        for (id, state) in shelves {
            guard case .failed = state else { continue }
            tokens[id] = nil
            Task { await load(id, token: token, from: core) }
        }
    }

    /// 要整理首页的模组换了，之前的答案都不算了
    func arrange(_ revision: Int32, by lists: ModListEdits) {
        guard revision != arranging else { return }
        arranging = revision
        if revision == 0 { return withAnimation(Motion.gentle) { arranged = [:] } }
        for id in shelves.keys { ask(id, lists) }
    }

    private func ask(_ id: ShelfId, _ lists: ModListEdits) {
        guard arranging != 0, let shelf = shelves[id]?.value else { return }
        let turn = arranging
        Task {
            let answer = (try? await lists.shelf(shelf: shelf)) ?? shelf
            // 等的工夫内容或模组又换了，那边会再问一次
            guard turn == arranging, shelf === shelves[id]?.value else { return }
            withAnimation(Motion.gentle) { arranged[id] = answer }
        }
    }

    /// `token` 变了才重新请求，来回滚动不会重复加载
    func load(_ id: ShelfId, token: String, from core: MusicCore) async {
        if let task = running[id] { await task.value }
        guard tokens[id] != token else { return }
        tokens[id] = token
        let task = Task { await fetch(id, from: core) }
        running[id] = task
        await task.value
        running[id] = nil
    }

    private func fetch(_ id: ShelfId, from core: MusicCore) async {
        if shelves[id]?.value == nil {
            withAnimation(Motion.gentle) { shelves[id] = .loading }
            if let saved = try? await core.cachedShelf(id: id) {
                shelves[id] = .ready(saved)
                ask(id, core.mods.lists)
            }
        }
        do {
            let fresh = try await core.shelf(id: id)
            guard fresh != shelves[id]?.value else { return }
            withAnimation(Motion.gentle) { shelves[id] = .ready(fresh) }
            ask(id, core.mods.lists)
        } catch {
            guard !error.isCancellation else { return tokens[id] = nil }
            if shelves[id]?.value == nil { withAnimation(Motion.gentle) { shelves[id] = .failed(error.kind) } }
        }
    }
}

extension ShelfId {
    enum Look {
        case songs, cards, artists, charts
        /// 歌单带一条封面颜色的底，`featured` 上下两排
        case playlists, featured
    }

    var look: Look {
        switch self {
        case .dailySongs, .latestSongs, .soaringSongs, .hotSongs, .theNewSongs, .privateRadar, .biliHot, .serverRandom: .songs
        case .hotArtists: .artists
        case .charts, .biliCharts: .charts
        case .recommendedPlaylists: .featured
        case .radarPlaylists, .dailyPlaylists, .selectedPlaylists, .podcasts, .hotPodcasts: .playlists
        default: .cards
        }
    }

    var title: LocalizedStringResource {
        switch self {
        case .dailySongs: "每日推荐"
        case .dailyPlaylists: "为你准备的歌单"
        case .recommendedPlaylists: "推荐歌单"
        case .latestSongs: "新歌速递"
        case .latestAlbums: "新碟上架"
        case .hotArtists: "热门歌手"
        case .charts: "排行榜"
        case .soaringSongs: "飙升榜"
        case .hotSongs: "热歌榜"
        case .theNewSongs: "新歌榜"
        case .biliCharts: "哔哩哔哩音乐榜"
        case .privateRadar: "私人雷达"
        case .radarPlaylists: "雷达歌单"
        case .selectedPlaylists: "精品歌单"
        case .podcasts: "推荐播客"
        case .hotPodcasts: "热门播客"
        case .serverRecent: "服务器最近添加"
        case .serverRandom: "服务器随机听"
        case .youtubePicks: "YouTube Music 推荐"
        default: "哔哩哔哩音乐热门"
        }
    }
}
