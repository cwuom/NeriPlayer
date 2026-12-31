import NeriCore
import SwiftUI

/// 平台歌单、专辑、歌手、收藏夹
struct CollectionPage: View {
    let ref: CollectionRef
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @State private var detail = Loadable<CollectionDetail>.loading
    @State private var results = PagedResults()
    @State private var attempt = 0
    @State private var isSaved: Bool?
    /// 取到的内容是模组的哪一份、哪个账号给的
    @State private var loadedOwner: String?
    /// 等着确认要从模组账号里移走的歌
    @State private var removing = Removal(songs: [])
    @State private var confirmsRemoval = false
    /// 服务器上的歌手，简介和热门歌曲比专辑晚到
    @State private var about: ServerArtistAbout?
    @State private var asks: ServerListQuestion?

    var body: some View {
        let shown = detail.value?.ref ?? ref
        let sections = detail.value?.sections ?? []
        TrackListPage(
            header: .init(
                title: shown.title, subtitle: subtitle(shown), description: about?.biography ?? detail.value?.description_ ?? "",
                covers: [shown.coverUrl ?? ref.coverUrl].compactMap { $0 }, symbol: ref.symbol, isRound: isArtist,
                playCount: isPodcast ? nil : shown.playCount, songCount: Int(shown.trackCount), listsEpisodes: isPodcast
            ),
            content: detail.map { _ in results.songs }, source: shown, showsCovers: showsCovers,
            emptyText: sections.isEmpty ? "这里还没有歌" : nil, details: isPodcast ? results.episodes.mapValues(\.line) : [:], songsTitle: songsTitle,
            // 只列了几首热门歌的歌手页，专辑等内容排在歌曲后面
            extraFollowsSongs: ref.platform == .youtube,
            more: results.hasMore ? .init(hasFailed: results.hasFailed, page: results.page, isBarren: results.isBarren) { Task { await loadMore() } } : nil,
            retry: { attempt += 1 }, editing: canRemove ? .init(remove: { (removing, confirmsRemoval) = ($0, true) }) : nil
        ) {
            if !results.songs.isEmpty {
                Button(results.hasMore ? "把已载入的 \(results.songs.count) 首存为本地歌单" : "存为本地歌单", systemImage: "square.and.arrow.down.on.square") { app.saveAsPlaylist(results.songs, name: shown.title) }
            }
            if app.mods.core.deeds.canLink(collection: shown) { Button("分享", systemImage: "square.and.arrow.up") { app.mods.share(shown) } }
            if ref.platform == .subsonic { ServerListActions(ref: shown, asks: $asks) }
        } extra: {
            ForEach(Array(sections.enumerated()), id: \.offset) { _, section in DetailShelf(section: section, fillsPage: sections.count == 1 && results.songs.isEmpty, zoom: zoom) }
            if let about { ServerArtistMore(about: about, zoom: zoom) }
        }
        .toolbar {
            if ref.canSave, let isSaved {
                Button(isSaved ? "取消收藏" : "加入收藏", systemImage: isSaved ? "star.fill" : "star") { toggleSaved(shown) }
                    .contentTransition(.symbolEffect(.replace))
                    .haptic(.selection, trigger: isSaved)
            }
            // 刚换账号的那一下，页面上还是前一个人的订阅，不能拿来给后一个人做决定
            if isPodcast, let value = detail.value, let account = app.accounts.netease?.userId, account == loadedOwner {
                let isOn = app.podcasts.isOn(ref.id, for: account) ?? value.isSubscribed
                Button(isOn ? "取消订阅" : "订阅", systemImage: isOn ? "checkmark.circle.fill" : "plus.circle") { subscribe(shown, !isOn, as: account) }
                    .contentTransition(.symbolEffect(.replace))
                    .disabled(app.podcasts.isWaiting(ref.id, for: account))
                    .haptic(.selection, trigger: isOn)
            }
            if ref.platform == .subsonic, ref.kind == .album || ref.kind == .artist { ServerHeart(ref: shown) }
        }
        .alert("从「\(shown.title)」移出 \(removing.songs.count) 首歌？", isPresented: $confirmsRemoval) {
            Button("移出", role: .destructive) { remove(removing, from: shown) }
            Button("取消", role: .cancel) {}
        } message: { if ref.platform == .subsonic { Text("会直接改动服务器上的歌单") } else { Text("会直接改动你在这个音源的账号") } }
        .modifier(ServerListQuestions(ref: shown, asks: $asks))
        .task(id: "\(attempt)-\(owner ?? "")") { await load() }
        .task(id: app.edits(of: ref)) { await reloadEdited() }
        .task {
            guard ref.platform == .subsonic, isArtist, about == nil, let found = try? await app.core.servers.about(artist: ref) else { return }
            withAnimation(Motion.gentle) { about = found }
        }
        .task(id: app.libraryRevision) {
            guard let list = try? await app.core.savedCollections() else { return }
            isSaved = list.contains { $0.key == ref.key }
        }
    }

    private var isArtist: Bool { ref.kind == .artist }
    private var isPodcast: Bool { ref.kind == .podcast }
    /// 播客多半每期都用同一张图，那就不重复摆，留出地方写日期和次数
    private var showsCovers: Bool {
        guard isPodcast else { return ref.kind != .album && ref.kind != .video }
        let own = (detail.value?.ref.coverUrl ?? ref.coverUrl).flatMap { URL(string: $0)?.lastPathComponent }
        return results.songs.count { $0.coverUrl.flatMap { URL(string: $0)?.lastPathComponent } != own } * 2 > results.songs.count
    }
    /// 播客有没有订阅、歌单和云盘里有什么都跟着账号走，换了人就不能再看着前一个人的
    private var owner: String? {
        switch (ref.platform, ref.kind) {
        case (.netease, .podcast), (.netease, .cloudDrive), (.netease, .playlist): app.accounts.netease?.userId ?? ""
        case (.bilibili, .watchLater), (.bilibili, .favoriteFolder): app.accounts.bilibili?.userId ?? ""
        case (.youtube, .playlist): app.accounts.youtube?.userId ?? ""
        default: ref.modSource.flatMap(app.mods.source)?.owner
        }
    }
    private var canRemove: Bool {
        guard (detail.value?.ref ?? ref).isEditable else { return false }
        return ref.platform == .subsonic || ref.modSource.flatMap(app.mods.source)?.canRemove == true
    }

    /// 歌单在这台设备上改过了，悄悄换成新的样子。这次没取到，下次回到这一页再取
    private func reloadEdited() async {
        let edits = app.edits(of: ref), list = results.list
        // 还在第一次取的时候改了，等取完再看，那时会从 load 里过来
        guard edits > results.edits, detail.value != nil else { return }
        guard let value = try? await app.core.catalog.detail(ref: ref), !Task.isCancelled else { return }
        withAnimation(Motion.gentle) { if results.refresh(value.songs, edits: edits, of: list) { detail = .ready(value) } }
    }

    private func remove(_ removal: Removal, from playlist: CollectionRef) {
        let songs = removal.songs
        app.perform {
            if playlist.platform == .subsonic { try await app.servers.remove(songs, from: playlist) } else { try await app.mods.remove(songs, from: playlist) }
            // 服务器的歌单随后会重新取一遍，没取到时至少移走的不再留着
            let gone = Set(songs.map(\.key))
            withAnimation(Motion.gentle) { results.songs.removeAll { gone.contains($0.key) } }
            removal.done()
        }
    }

    private var songsTitle: SongsTitle? {
        guard isArtist, !results.songs.isEmpty else { return nil }
        return .init(text: ref.platform == .bilibili ? "投稿" : "热门歌曲", all: detail.value?.allSongs.map(Route.collection))
    }

    private func toggleSaved(_ shown: CollectionRef) {
        let wanted = !(isSaved ?? false)
        isSaved = wanted
        app.setSaved(shown, wanted)
    }

    private func subscribe(_ shown: CollectionRef, _ isOn: Bool, as account: String) {
        app.perform {
            try await app.podcasts.change(ref.id, for: account, to: isOn) { try await app.core.setPodcastSubscribed(ref: shown, isOn: isOn, userId: account) }
        }
    }

    private func subtitle(_ ref: CollectionRef) -> String {
        var line = ref.subtitle
        if let followers = detail.value?.followers, followers > 0 {
            line = isPodcast ? [line, String(localized: "\(compactCount(followers)) 人订阅")].filter { !$0.isEmpty }.joined(separator: " · ") : String(localized: "\(compactCount(followers)) 粉丝")
        }
        if ref.caption != ref.subtitle { line = ref.caption }
        let source = ref.modSource.flatMap(app.mods.source)?.title ?? String(localized: ref.platform.displayName)
        return [line, source].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    private func load() async {
        // 换了账号，编号一样也可能是另一个歌单。来源还没读出来时不算
        if let owner {
            if let loadedOwner, loadedOwner != owner { (detail, results) = (.loading, PagedResults()) }
            loadedOwner = owner
        }
        if detail.value == nil {
            detail = .loading
            let turn = app.podcasts.turn(ref.id, for: owner ?? "")
            let edits = app.edits(of: ref)
            // 稍后再看的编号就是账号，不能把现在这个人的当成他的
            if ref.kind == .watchLater, owner != ref.id { return detail = .failed(.loginRequired) }
            do {
                let value = try await app.core.catalog.detail(ref: ref)
                guard !Task.isCancelled else { return }
                results = PagedResults(SearchPage(songs: value.songs, collections: [], hasMore: value.next != nil, cursor: value.next, episodes: value.episodes))
                if isPodcast, let owner, !owner.isEmpty { app.podcasts.learn(value.isSubscribed, ref.id, for: owner, asked: turn) }
                results.edits = edits
                withAnimation(Motion.gentle) { detail = .ready(value) }
                try? await app.core.recordOpen(ref: value.ref)
                await reloadEdited()
            } catch {
                guard !Task.isCancelled, !error.isCancellation else { return }
                return withAnimation(Motion.gentle) { detail = .failed(error.kind) }
            }
        }
        // 歌单要整张载入，播放全部和下载全部才完整；歌手的投稿可能有几千条，播客可能更新了很多年，模组的歌单可能没有尽头，滑到再取
        while !isArtist, results.songs.count < (isPodcast ? 500 : ref.modSource == nil ? .max : 2_000), results.hasMore, !results.hasFailed, !results.isBarren, !Task.isCancelled { await loadMore() }
    }

    private func loadMore() async {
        // 正在取的那一页还没回来，等一下再看
        guard let next = results.startNext() else { return (try? await Task.sleep(for: .milliseconds(200))) ?? () }
        let list = results.list
        do {
            let page = try await app.core.catalog.more(ref: detail.value?.ref ?? ref, cursor: next.cursor)
            // 等的时候换了账号，这一页是给前一张列表取的
            if results.list == list { results.append(page) }
        } catch {
            guard results.list == list else { return }
            if Task.isCancelled || error.isCancellation { results.pause() } else { results.fail(error.kind) }
        }
    }
}

private extension EpisodeFacts {
    /// 写在每一期标题下面：发布日期和收听次数。今年的不写年份
    var line: String {
        let date = Date(timeIntervalSince1970: Double(publishedAt) / 1000)
        let style = Date.FormatStyle.dateTime.month(.defaultDigits).day()
        let day = publishedAt > 0 ? date.formatted(Calendar.current.isDate(date, equalTo: .now, toGranularity: .year) ? style : style.year()) : ""
        return [day, plays > 0 ? String(localized: "播放 \(compactCount(plays)) 次") : ""].filter { !$0.isEmpty }.joined(separator: " · ")
    }
}

/// 歌手页里横着放的一栏：专辑、合集、精选歌单；整页只有这一栏时铺成网格
struct DetailShelf: View {
    let section: DetailSection
    let fillsPage: Bool
    let zoom: Namespace.ID
    @Environment(Router.self) private var router

    @State private var width: CGFloat = 0

    var body: some View {
        Group {
            VStack(alignment: .leading, spacing: 12) {
                SectionTitle(title) { if let more = section.more { Button { router.open(.collection(more)) } label: { Text("查看全部").easyToTap() }.buttonStyle(.borderless) } }
                if !fillsPage, !section.collections.isEmpty {
                    Rail(section.collections, id: \.key, words: \.words) { CollectionCard(collection: $0, size: 132, zoom: zoom) } sample: { CollectionFace(sample: $0, size: 132) }
                }
                if !section.songs.isEmpty { SongPages(songs: section.songs) }
            }
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            // 列表里放懒加载的网格，行高会算错。一排就是列表的一行
            if fillsPage, width > 0 { grid }
        }
        .padding(.vertical, 10)
        .listRowInsets(.init())
        .listRowSeparator(.hidden)
        .selectionDisabled()
        .moveDisabled(true)
        .deleteDisabled(true)
        // 列表行里的 NavigationLink 会被系统加上箭头
        .navigationLinkIndicatorVisibility(.hidden)
    }

    private var grid: some View {
        let layout = CollectionGrid.layout(in: width), all = section.collections
        return ForEach(Array(stride(from: 0, to: all.count, by: layout.columns)), id: \.self) { start in
            HStack(alignment: .top, spacing: 16) {
                ForEach(all[start..<min(start + layout.columns, all.count)], id: \.key) { CollectionCard(collection: $0, size: layout.size, zoom: zoom) }
            }
            .padding(.horizontal, 20)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var title: Text {
        switch section.kind {
        case .albums: Text("专辑")
        case .seasons: Text("合集与系列")
        case .songs where section.title.isEmpty: Text("歌曲")
        case .artists where section.title.isEmpty: Text("歌手")
        case .playlists where section.title.isEmpty: Text("歌单")
        default: Text(verbatim: section.title)
        }
    }
}

/// 歌手或频道某一栏的全部内容
struct CreatorItemsPage: View {
    let ref: CollectionRef
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app

    var body: some View {
        ScrollView {
            PagedContent(id: ref.key + ref.ownerId + (ref.modSource.flatMap(app.mods.source)?.owner ?? ""), zoom: zoom) { _, cursor in try await app.core.catalog.more(ref: ref, cursor: cursor) }
        }
        .buildsRowMenusAtRest()
        .navigationTitle(ref.title)
        .toolbarTitleDisplayMode(.inline)
    }
}

/// 主页某一排歌曲的完整列表；每日推荐还能翻看前几天的
struct ShelfPage: View {
    let id: ShelfId
    @Environment(AppModel.self) private var app
    @State private var shelf = Loadable<Shelf>.loading
    @State private var attempt = 0
    /// 历史日推的日期，会员才有
    @State private var dates: [String] = []
    @State private var date: String?
    /// 推荐是给这个人的，换了账号要重新取
    private var account: String { app.accounts.netease?.userId ?? "" }
    @Environment(\.scenePhase) private var scenePhase
    /// 没取到今天的，现在列着的是之前那批
    @State private var isStale = false
    /// 日推早上换一批，停在这一页过了夜，回到应用时要换成新的
    private var batch: Int {
        guard id == .dailySongs, date == nil else { return 0 }
        // 读一下它，切回应用时才会重新算
        _ = scenePhase
        return Date.now.recommendationBatch
    }

    var body: some View {
        let songs = shelf.value?.songs ?? []
        TrackListPage(
            header: .init(title: String(localized: id.title), subtitle: date.map(dayTitle) ?? "", covers: distinctCovers(songs)),
            content: shelf.map(\.songs), notes: shelf.value?.notes ?? [:], retry: { attempt += 1 }
        ) {
            if !songs.isEmpty {
                Button("存为本地歌单", systemImage: "square.and.arrow.down.on.square") { app.saveAsPlaylist(songs, name: String(localized: id.title)) }
            }
        } extra: { EmptyView() }
        .toolbar {
            if !dates.isEmpty {
                Menu("往日推荐", systemImage: "calendar") {
                    Picker("往日推荐", selection: $date) {
                        Text("今天").tag(String?.none)
                        ForEach(dates, id: \.self) { Text(dayTitle($0)).tag(Optional($0)) }
                    }
                }
            }
        }
        .task(id: "\(date ?? "")-\(attempt)-\(app.mods.arranging.shelves)-\(account)-\(batch)") { await load() }
        // 前一个账号能看的日子，后一个不一定能看
        .onChange(of: account) { (date, dates, isStale) = (nil, [], false) }
        .onChange(of: date) { isStale = false }
        .onChange(of: scenePhase) { if scenePhase == .active, isStale { attempt += 1 } }
        .task(id: account) {
            guard id == .dailySongs, let found = try? await app.core.catalog.dailyDates(), !Task.isCancelled else { return }
            dates = found
        }
    }

    private func load() async {
        // 只是再试一次的话，旧的先留着，正在多选的歌不能被清掉
        if !isStale { shelf = .loading }
        isStale = false
        do {
            var value = if let date { try await app.core.catalog.dailySongs(date: date) } else { try await today() }
            if app.mods.arranging.shelves != 0 { value = (try? await app.mods.core.lists.shelf(shelf: value)) ?? value }
            guard !Task.isCancelled else { return }
            withAnimation(Motion.gentle) { shelf = .ready(value) }
        } catch { if !Task.isCancelled, !error.isCancellation { shelf = .failed(error.kind) } }
    }

    /// 主页刚载入过，直接用那一份，免得点进来又变了顺序。昨天的日推只在连不上网时顶一下
    private func today() async throws -> Shelf {
        func saved(since: Int64) async -> Shelf? {
            guard let shelf = try? await app.core.cachedShelf(id: id, sinceMs: since), !shelf.songs.isEmpty else { return nil }
            return shelf
        }
        if let fresh = await saved(since: id == .dailySongs ? Date.now.recommendationsSince : 0) { return fresh }
        do {
            let answer = try await app.core.shelf(id: id)
            // 平台偶尔回一份空的
            guard answer.songs.isEmpty, let old = await saved(since: 0) else { return answer }
            isStale = true
            return old
        } catch {
            guard !error.isCancellation, let old = await saved(since: 0) else { throw error }
            isStale = true
            return old
        }
    }

    private func dayTitle(_ date: String) -> String {
        guard let day = try? Date(date, strategy: .iso8601.year().month().day()) else { return date }
        return day.formatted(Date.FormatStyle(timeZone: .gmt).month().day().weekday(.wide))
    }
}
