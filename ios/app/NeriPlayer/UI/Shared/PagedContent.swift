import NeriCore
import SwiftUI

/// 一页一页取回来的歌和歌单，去掉重复的接在一起
struct PagedResults {
    /// 每次从头载入都是新的一张。等下一页的时候换过了，取回来的就不能再接上去
    let list = UUID()
    var songs: [Song] = []
    var collections: [CollectionRef] = []
    /// 播客每一期的发布时间和收听次数
    var episodes: [String: EpisodeFacts] = [:]
    /// 已经取到第几页
    var page: Int32 = 0
    var cursor: String?
    var hasMore = false
    var isLoadingMore = false
    /// 这些歌是列表在这里改过几次以后的
    var edits = 0
    /// 下一页没取到的原因
    private(set) var failure: ErrorKind?
    var hasFailed: Bool { failure != nil }

    /// 连着几页都没有新内容。模组可能把一整页都过滤掉了
    private var barrenPages = 0

    var isEmpty: Bool { songs.isEmpty && collections.isEmpty }
    /// 连着好几页都是空的，别再自己往下取
    var isBarren: Bool { barrenPages > 4 }
    /// 屏幕上没有新的行出现，就不会有人滑到底，要自己接着取。几页都这样就算了
    var goesOn: Bool { hasMore && !hasFailed && (1...4).contains(barrenPages) }
    /// 自己不往下取了，后面却还有，要让用户点一下接着找
    var isWaiting: Bool { hasMore && isBarren && !hasFailed && !isLoadingMore }

    init() {}

    init(_ first: SearchPage) {
        songs = Self.new(first.songs, beside: [], by: \.key)
        collections = Self.new(first.collections, beside: [], by: \.key)
        episodes = first.episodes
        cursor = first.cursor
        hasMore = first.hasMore
        barrenPages = isEmpty ? 1 : 0
    }

    /// 翻页期间平台的排序会变，同一首可能出现两次
    mutating func append(_ next: SearchPage) {
        let count = songs.count + collections.count
        songs += Self.new(next.songs, beside: songs, by: \.key)
        collections += Self.new(next.collections, beside: collections, by: \.key)
        episodes.merge(next.episodes) { $1 }
        page += 1
        cursor = next.cursor
        hasMore = next.hasMore
        isLoadingMore = false
        barrenPages = songs.count + collections.count > count ? 0 : barrenPages + 1
    }

    /// 列表改过以后又取了一遍。等的时候换成了别的一张，或者更晚的改动先取到了，就不能再换上去
    mutating func refresh(_ songs: [Song], edits: Int, of list: UUID) -> Bool {
        guard list == self.list, edits > self.edits else { return false }
        (self.songs, self.edits) = (songs, edits)
        return true
    }

    /// 同一页里也会有重复的，YouTube 的歌单可以把一首歌加进去两次
    private static func new<Item>(_ items: [Item], beside known: [Item], by key: (Item) -> String) -> [Item] {
        var seen = Set(known.map(key))
        return items.filter { seen.insert(key($0)).inserted }
    }

    /// 取到一半离开了，不算失败，回来接着取
    mutating func pause() { isLoadingMore = false }

    mutating func fail(_ reason: ErrorKind) {
        isLoadingMore = false
        failure = reason
    }

    /// 轮到取下一页时返回要取的页码和游标
    mutating func startNext() -> (page: Int32, cursor: String?)? {
        guard hasMore, !isLoadingMore else { return nil }
        isLoadingMore = true
        failure = nil
        return (page + 1, cursor)
    }
}

struct LoadMoreButton: View {
    let action: () -> Void

    var body: some View { Button("加载更多", action: action).font(.subheadline).buttonStyle(.borderless).frame(maxWidth: .infinity, minHeight: 44) }
}

/// 铺满整行的封面网格，左右和标题对齐
struct CollectionGrid: View {
    let collections: [CollectionRef]
    let zoom: Namespace.ID
    var nearEnd: () -> Void = {}
    @State private var width: CGFloat = 0

    static func layout(in width: CGFloat) -> (columns: Int, size: CGFloat) {
        let room = max(0, width - 40)
        let columns = max(2, Int((room + 16) / 200))
        return (columns, max(0, (room - CGFloat(columns - 1) * 16) / CGFloat(columns)))
    }

    var body: some View {
        let layout = Self.layout(in: width)
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 16, alignment: .top), count: layout.columns), spacing: 20) {
            ForEach(Array(collections.enumerated()), id: \.element.key) { index, item in
                CollectionCard(collection: item, size: layout.size, zoom: zoom).onAppear { if index >= collections.count - 6 { nearEnd() } }
            }
        }
        .padding(.horizontal, 20)
        .frame(maxWidth: .infinity)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    }
}

/// 封面网格或歌曲列表，放在 ScrollView 里，滑到底接着载入
struct PagedContent: View {
    /// 换了就从头载入
    let id: String
    let zoom: Namespace.ID
    var emptyText: LocalizedStringKey = "这里还没有内容"
    let load: (Int32, String?) async throws -> SearchPage

    @Environment(AppModel.self) private var app
    @State private var results = Loadable<PagedResults>.loading
    @State private var attempt = 0
    @State private var loaded: String?

    var body: some View {
        VStack(spacing: 0) {
            switch results {
            case .loading:
                ProgressView().padding(.top, 140).frame(maxWidth: .infinity)
            case .failed(let kind):
                FailureView(kind: kind) { attempt += 1 }.padding(.top, 80)
            // 前几页可能全被来源过滤掉了，后面还有就接着找
            case .ready(let value) where value.isEmpty && (value.isLoadingMore || value.goesOn):
                ProgressView().padding(.top, 140).frame(maxWidth: .infinity)
            case .ready(let value) where value.isEmpty && value.hasFailed:
                FailureView(kind: value.failure ?? .unknown) { loadMore() }.padding(.top, 80)
            case .ready(let value) where value.isEmpty:
                ContentUnavailableView {
                    Label(emptyText, systemImage: "music.note.list")
                } actions: { if value.isWaiting { LoadMoreButton(action: loadMore) } }
                .padding(.top, 80)
            case .ready(let value):
                if !value.collections.isEmpty { CollectionGrid(collections: value.collections, zoom: zoom, nearEnd: loadMore).padding(.vertical, 20) }
                if !value.songs.isEmpty { list(value) }
                if value.hasFailed {
                    Button("后面的没有载入，点这里重试") { loadMore() }.font(.subheadline).padding(.vertical, 16)
                } else if value.isLoadingMore {
                    ProgressView().padding(.vertical, 20)
                } else if value.isWaiting { LoadMoreButton(action: loadMore).padding(.vertical, 8) }
            }
        }
        .frame(maxWidth: .infinity)
        .task(id: "\(id)-\(attempt)") { await start() }
    }

    private func list(_ value: PagedResults) -> some View {
        LazyVStack(spacing: 14) {
            ForEach(Array(value.songs.enumerated()), id: \.element.key) { index, song in
                SongRow(song: song, showsDuration: true) { app.player.play(value.songs, at: index) }
                    .onAppear { if index >= value.songs.count - 8 { loadMore() } }
            }
        }
        .padding(.leading, 20)
        .padding(.trailing, 12)
        .padding(.vertical, 12)
    }

    private func start() async {
        // 从下一页返回时视图会重新出现，已经载入的不能清掉
        guard loaded != id || results.value == nil else { return }
        results = .loading
        do {
            let first = try await load(0, nil)
            guard !Task.isCancelled else { return }
            loaded = id
            let fresh = PagedResults(first)
            withAnimation(Motion.gentle) { results = .ready(fresh) }
            if fresh.goesOn { loadMore() }
        } catch { if !Task.isCancelled, !error.isCancellation { results = .failed(error.kind) } }
    }

    private func loadMore() {
        guard case .ready(var value) = results, let next = value.startNext() else { return }
        results = .ready(value)
        let list = value.list
        Task {
            let answer: Result<SearchPage, any Error>
            do { answer = .success(try await load(next.page, next.cursor)) } catch { answer = .failure(error) }
            // 等的时候可能已经换了排法，或者换走又换回来重新取过
            guard case .ready(var value) = results, value.list == list else { return }
            switch answer {
            case .success(let page): value.append(page)
            case .failure(let error): value.fail(error.kind)
            }
            results = .ready(value)
            if value.goesOn { loadMore() }
        }
    }
}
