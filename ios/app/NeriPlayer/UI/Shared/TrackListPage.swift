import NeriCore
import SwiftUI

/// 歌单里歌的排法。默认就是歌单自己的顺序
enum SongOrder: String, CaseIterable, Identifiable {
    case original, reversed, title, artist, album, track, length, file

    var id: Self { self }

    var title: LocalizedStringKey {
        switch self {
        case .original: "默认顺序"
        case .reversed: "倒过来"
        case .title: "按歌名"
        case .artist: "按歌手"
        case .album: "按专辑"
        case .track: "按专辑曲序"
        case .length: "按时长"
        case .file: "按文件名"
        }
    }

    private func byTrack(_ songs: [Song]) -> [Song] {
        let keyed: [(song: Song, album: String, position: Int32)] = songs.map { ($0, $0.album.isEmpty ? "\u{FFFF}" : $0.album, $0.albumPosition) }
        let sorted = keyed.sorted { a, b in
            if a.album == b.album { return a.position < b.position }
            return a.album.localizedStandardCompare(b.album) == .orderedAscending
        }
        return sorted.map(\.song)
    }

    func sort(_ songs: [Song]) -> [Song] {
        func byText(_ text: (Song) -> String) -> [Song] {
            // 先取好再排，比较时反复跨语言取字段很慢
            songs.map { ($0, text($0)) }.sorted { $0.1.localizedStandardCompare($1.1) == .orderedAscending }.map(\.0)
        }
        return switch self {
        case .original: songs
        case .reversed: songs.reversed()
        case .title: byText(\.title)
        case .artist: byText { $0.artist + "\n" + $0.album }
        case .album: byText { $0.album.isEmpty ? "\u{FFFF}" : $0.album }
        case .track: byTrack(songs)
        case .length: songs.sorted { $0.durationMs > $1.durationMs }
        case .file: byText { $0.relativePath ?? $0.title }
        }
    }
}

/// 后面还有没载入的歌，滑到底时接着取
struct MoreSongs {
    var hasFailed = false
    /// 取到第几页了。有的页一首新的都没有，光看歌数不知道又取了一页
    var page: Int32 = 0
    /// 连着好几页都是空的，要人点了才接着取
    var isBarren = false
    let load: () -> Void
}

/// 歌曲上方的小标题，歌手页上才有
struct SongsTitle {
    var text: LocalizedStringKey
    /// 完整列表在另一个页面时，从这里过去
    var all: Route?
}

/// 要从列表里移走的歌。移走了才调用 `done`，取消确认时选好的还在
struct Removal {
    let songs: [Song]
    var done: () -> Void = {}
}

/// 歌单页怎么排，只看页面自己有多大：iPad 开着侧栏或者分屏时，剩下的地方可能和手机差不多
nonisolated enum TrackListLayout: Equatable {
    /// 封面居中，歌在下面
    case narrow
    /// 封面在左、歌名和按钮在右，歌在下面
    case wide
    /// 封面、歌名和按钮单独占左边一栏，歌从右边一栏的顶上排起
    case split(panel: CGFloat, cover: CGFloat)

    /// - Parameter isPad: 折叠屏 iPhone 的标签栏和搜索框都在底下，不分栏
    init(_ size: CGSize, isPad: Bool) {
        if size.width < 600 {
            self = .narrow
        } else if isPad, size.width >= 900, size.width > size.height, size.height >= 600 {
            let panel = min(max(size.width * 0.29, 300), 370)
            // 矮一点的屏幕上封面收小，按钮才不会落到迷你播放器底下
            self = .split(panel: panel, cover: min(panel - 40, size.height * 0.39))
        } else {
            self = .wide
        }
    }
}

/// 歌单、专辑、歌手、本地列表共用的详情页：封面、标题、三个数字、一排操作，下面是歌
struct TrackListPage<Actions: View, Extra: View>: View {
    struct Header {
        var title: String
        var subtitle = ""
        var description = ""
        var covers: [String] = []
        var symbol = "music.note.list"
        var isRound = false
        /// 没有这个数字的列表不显示那一块
        var playCount: Int64?
        /// 分批载入的列表一共有多少首，不知道时为 0
        var songCount = 0
        /// 播客论期不论首
        var listsEpisodes = false
    }

    /// 能改的列表才有：拖动排序、插到指定位置、从列表里移走
    struct Editing {
        var move: (([String]) -> Void)?
        var insert: (([String], Int) -> Void)?
        var removeTitle: LocalizedStringKey = "移出歌单"
        var remove: (Removal) -> Void
    }

    /// 本地歌单自己记着排序方式，点排序时打开它的面板，不用页面里临时的排法
    struct Sorting {
        /// 不是歌单自己的顺序时，显示现在按什么排
        var label: String?
        var isDescending = false
        let open: () -> Void
    }

    struct EmptyAction {
        let title: LocalizedStringKey
        let symbol: String
        let run: () -> Void
    }

    /// 列哪些歌、怎么排，两样里选一样。一直在歌曲上面，搜索时也能换
    struct Choice {
        let title: LocalizedStringKey
        let first: LocalizedStringKey
        let second: LocalizedStringKey
        let isSecond: Binding<Bool>
    }

    let header: Header
    let content: Loadable<[Song]>
    var choice: Choice?
    /// 从本地歌单里播放时记下是哪一张，用来统计歌单的播放次数
    var playlist: Int64 = 0
    /// 平台上的歌单和专辑，播放时记下来，队列里能回到这一页
    var source: CollectionRef?
    /// 本机的专辑和歌手没有 `source`，由外面说是哪个
    var spot: ModSpot?
    /// 专辑里每首封面都一样，只显示序号
    var showsCovers = true
    /// 每首歌在第几碟，和歌曲一一对应；按原来的顺序看时分碟列出来
    var discs: [Int] = []
    /// 没有歌但有别的内容可看时不写
    var emptyText: LocalizedStringKey? = "这里还没有歌"
    /// 空着的时候接下来能做什么，写了它时 `emptyText` 是说明
    var emptyAction: EmptyAction?
    /// 每首歌第三行的小字，键是歌曲标识
    var notes: [String: String] = [:]
    /// 代替“歌手 · 专辑”的那一行
    var details: [String: String] = [:]
    /// 列的都是存在本机的文件，平台上的歌也补进文件里
    var listsFiles = false
    var songsTitle: SongsTitle?
    /// 额外内容排在歌曲后面
    var extraFollowsSongs = false
    var more: MoreSongs?
    let retry: () -> Void
    var editing: Editing?
    var sorting: Sorting?
    /// “更多”菜单里排在通用操作后面的
    @ViewBuilder var actions: Actions
    @ViewBuilder var extra: Extra

    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.verticalSizeClass) private var heightClass
    @Environment(\.dynamicTypeSize) private var typeSize
    private let isPad = UIDevice.current.userInterfaceIdiom == .pad
    @State private var measured: TrackListLayout?
    private var layout: TrackListLayout { measured ?? (sizeClass == .regular ? .wide : .narrow) }
    private var isWide: Bool { layout == .wide }
    private var isSplit: Bool { panelWidth > 0 }
    private var panelWidth: CGFloat { if case .split(let panel, _) = layout { panel } else { 0 } }
    /// 手机横过来时封面收小，不然播放键一打开就压在迷你播放器底下
    private var coverSide: CGFloat {
        if case .split(_, let cover) = layout { return cover }
        return heightClass == .compact ? 132 : isWide ? 220 : 196
    }
    @State private var palette: Palette?
    @State private var showsTitle = false
    @State private var showsDescription = false
    @State private var filter = ""
    /// 找到的歌，越像的越靠前；没在找时为空。第一次的结果出来之前页面不动
    @State private var found: Found?
    /// 搜索表和它是给哪一版列表建的。几千首要建好一会儿，所以每版只建一次，打字不会从头再来
    @State private var table: (listing: UUID, index: SongIndex)?
    @State private var lyrics = LyricFinder()
    /// 名字对不上、只有歌词对得上的歌，接在 `found` 后面
    @State private var sung: [Listing.Line] = []
    /// 要在行里写出来的那句歌词，键是歌曲标识
    @State private var sungLines: [String: LyricFinding] = [:]
    /// 从媒体库的歌词结果过来时要滑到的那首。只在页面第一次出现时有
    @State private var located = Router.shared.locating
    /// 正在列表里找歌。键盘占去半屏，封面和歌名让开，找到的才看得见
    private var isFiltering: Bool { found != nil }
    /// 打了字，第一次的结果还没出来。这时列着的是没筛过的歌，“全选”“全部下载”不能用在它们身上
    private var isAwaitingResults: Bool { !words.isEmpty && !isFiltering }
    /// 筛选时从第几页开始往后找的
    @State private var searchedFrom: Int32 = 0
    @State private var order = SongOrder.original
    /// 排好序的歌。几千首时每次重画都排一遍会卡
    @State private var listing = Listing([])
    private var songs: [Song] { listing.songs }
    /// 这一页自己的歌，换上了这台设备上改过的名字
    @State private var own: [Song] = []
    /// `own` 每变一次加一，模组据此重新整理
    @State private var edition = 0
    /// 模组整理过的样子，回答之前先照原样显示
    @State private var modded: [Song]?
    @State private var curable = CurableSongs()
    @State private var isSelecting = false
    @State private var inserting: Set<String>?
    @State private var selection: Set<String> = []
    /// 多选按钮有多高，第一次量到之前先用一行的
    @State private var barHeight: CGFloat = 66
    /// 正在放的歌在这张列表里，而且滑到看不见的地方去了
    @State private var isPlayingHidden = false
    @State private var visible = VisibleRows()

    var body: some View {
        ScrollViewReader { scroller in
            list.overlay(alignment: .bottomTrailing) {
                if isPlayingHidden, !isSelecting { LocateButton { locate(scroller) } }
            }
            .task(id: listing.id) { await reach(scroller) }
        }
        // 列表一直是同一个，旋转、开合侧栏时滑到哪里、搜着什么都还在
        .padding(.leading, panelWidth)
        .overlay(alignment: .topLeading) { if isSplit { panel.frame(width: panelWidth) } }
        .background(alignment: .top) { glow }
        // 高度连同键盘挡住的一起算，不然竖着拿时一打字就成了横的
        .background {
            Color.clear.onGeometryChange(for: TrackListLayout.self) { [isPad] in TrackListLayout($0.size, isPad: isPad) } action: { measured = $0 }.ignoresSafeArea(edges: .vertical)
        }
        .animation(Motion.gentle, value: isPlayingHidden)
        .onAppear { router.locating = nil }
        .onDisappear { lyrics.pause() }
        .onChange(of: app.player.song?.key) { checkPlaying() }
        .onChange(of: songs.count) { checkPlaying() }
        .onChange(of: filter) { old, _ in
            if old.isEmpty { searchedFrom = more?.page ?? 0 }
            if words.isEmpty, isFiltering { withAnimation(Motion.gentle) { stopFinding() } }
            checkPlaying()
        }
        .task(id: words.isEmpty ? nil : listing.id) { await buildTable() }
        .task(id: Search(words: words, table: table?.listing, isComplete: more == nil, revision: app.libraryRevision, isOffline: app.isOffline)) { await find() }
        .onChange(of: lyrics.findings) { addSung() }
    }

    private struct Found {
        /// 是在哪一版列表里找的
        let listing: UUID
        let lines: [Listing.Line]
    }

    /// 只改了歌词，或者最后一页没有新歌时，列表还是那些歌，所以也看曲库是哪一版、载入完了没有
    private struct Search: Equatable {
        let words: String
        let table: UUID?
        let isComplete: Bool
        let revision: Int64
        let isOffline: Bool
    }

    private func buildTable() async {
        guard !words.isEmpty, table?.listing != listing.id else { return }
        let listing = listing
        guard let index = try? await app.core.songIndex(songs: listing.songs), !Task.isCancelled else { return }
        table = (listing.id, index)
    }

    private func find() async {
        let listing = listing
        guard !words.isEmpty, let table, table.listing == listing.id, let places = try? await table.index.find(query: words), !Task.isCancelled else { return }
        // 等的时候列表换了，这些行号就对不上了，等新的搜索表建好会再找一遍
        guard self.listing.id == listing.id else { return }
        let next = Found(listing: listing.id, lines: places.map { listing.lines[$0.intValue] })
        if isFiltering { found = next } else { withAnimation(Motion.gentle) { found = next } }
        addSung()
        guard !header.listsEpisodes else { return }
        lyrics.find(words, in: listing.songs, version: listing.id, isComplete: more == nil, app: app, hasOthers: !next.lines.isEmpty)
    }

    private func stopFinding() {
        found = nil
        lyrics.clear()
        addSung()
    }

    /// 歌词找到的接在名字找到的后面，播放、菜单和多选不用分开处理
    private func addSung() {
        let findings = found == nil ? [] : lyrics.findings.songs
        guard !findings.isEmpty else { return (sung, sungLines) = ([], [:]) }
        let named = Set(found?.lines.map(\.id) ?? []), ranks = Dictionary(findings.enumerated().map { ($1.song.key, $0) }) { first, _ in first }
        sung = listing.lines.filter { ranks[$0.id] != nil && !named.contains($0.id) }.sorted { ranks[$0.id, default: 0] < ranks[$1.id, default: 0] }
        sungLines = Dictionary(sung.map { ($0.id, findings[ranks[$0.id, default: 0]]) }) { first, _ in first }
    }

    /// 换一批歌或者换了排法。新的结果还没找好时先用旧的，不在了的去掉，行号跟着新的走
    private func show(_ songs: [Song]) {
        listing = Listing(songs)
        guard let found else { return }
        let lines = Dictionary(listing.lines.map { ($0.id, $0) }) { first, _ in first }
        self.found = Found(listing: found.listing, lines: found.lines.compactMap { lines[$0.id] })
        addSung()
    }

    /// 从歌词结果过来时滑到那首歌，只滑一次。先认同一首；歌单里放的可能是别的版本，再看歌名和歌手
    private func reach(_ scroller: ScrollViewProxy) async {
        guard let target = located?.song, sungLines.isEmpty, !listing.lines.isEmpty else { return }
        let row = listing.lines.first { $0.id == target.key } ?? listing.lines.first { $0.song.title == target.title && $0.song.artist == target.artist }
        // 行刚交给列表时还没排好，马上滑会停在原处
        guard let row, (try? await Task.sleep(for: .milliseconds(60))) != nil else { return }
        sungLines = [row.id: located].compactMapValues { $0 }
        located = nil
        scroller.scrollTo(row.id, anchor: .center)
    }

    private func locate(_ scroller: ScrollViewProxy) {
        guard let key = app.player.song?.key else { return }
        withAnimation(Motion.gentle) { scroller.scrollTo(key, anchor: .center) }
    }

    private func checkPlaying() {
        guard filter.isEmpty, let key = app.player.song?.key, !visible.keys.contains(key) else { return isPlayingHidden = false }
        isPlayingHidden = listing.lines.contains { $0.id == key }
    }

    /// 只有正在放的那一行进出屏幕时才要重看一遍
    private func rowMoved(_ key: String, isVisible: Bool) {
        if isVisible { visible.keys.insert(key) } else { visible.keys.remove(key) }
        if key == app.player.song?.key { checkPlaying() }
    }

    private var list: some View {
        let shown = shown
        // 搜到歌时先列歌，下载进度、专辑这些排到后面；一首都没找到时留在原处，页面不会整个空掉
        let extraIsLast = extraFollowsSongs || isFiltering && !shown.isEmpty
        // 歌刚载入、还没在里面找过时不能说没有
        let isMissing = found?.listing == listing.id && shown.isEmpty && more == nil && hasNothingElseToSay && (header.listsEpisodes || lyrics.hasNothing(for: words))
        return List(selection: $selection) {
            if !isSplit {
                VStack(spacing: 18) {
                    // 只对找到的这些歌生效，和多选里的“全选”一样，藏起来的不会跟着被下载
                    if isFiltering { buttons(shown.map(\.song)).frame(maxWidth: 460) } else { top }
                    modCards
                }
                .listRowSeparator(.hidden)
                .listRowBackground(Color.clear)
                .listRowInsets(.init(top: 8, leading: 20, bottom: 14, trailing: 20))
                .selectionDisabled()
                .moveDisabled(true)
                .deleteDisabled(true)
            }
            if !isSelecting, let choice {
                Picker(choice.title, selection: choice.isSecond) {
                    Text(choice.first).tag(false)
                    Text(choice.second).tag(true)
                }
                .pickerStyle(.segmented)
                .listRowSeparator(.hidden)
                .listRowBackground(Color.clear)
                .selectionDisabled()
            }
            // 排在最前面，不然会被键盘挡住
            if isMissing { ContentUnavailableView.search(text: filter).listRowSeparator(.hidden).listRowBackground(Color.clear) }
            if !isSelecting, !extraIsLast { extra.listRowBackground(Color.clear) }
            if !isSelecting, let songsTitle, !isMissing || songsTitle.all != nil { titleRow(songsTitle).listRowBackground(Color.clear) }
            switch content {
            case .loading:
                SkeletonRows().listRowBackground(Color.clear)
            case .failed(let kind):
                FailureView(kind: kind, source: source?.modSource, retry: retry).listRowSeparator(.hidden).listRowBackground(Color.clear)
            case .ready(let list) where list.isEmpty && more == nil:
                if let emptyText { emptiness(emptyText).listRowSeparator(.hidden).listRowBackground(Color.clear) }
            case .ready:
                rows(shown)
                if isFiltering, LyricSearchStatus.isShown(lyrics.findings, hasOthers: !shown.isEmpty) { lyricStatus }
                if let more { footer(more).listRowBackground(Color.clear) }
            }
            if !isSelecting, extraIsLast { extra.listRowBackground(Color.clear) }
        }
        .environment(\.editMode, .constant(isSelecting ? .active : .inactive))
        .listStyle(.plain)
        .buildsRowMenusAtRest()
        .contentMargins(.bottom, isSelecting ? barHeight + 18 : 24, for: .scrollContent)
        .scrollContentBackground(.hidden)
        .navigationTitle(isSplit ? "" : isSelecting ? String(localized: "已选 \(selection.count) 首") : (showsTitle || isFiltering ? header.title : ""))
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(isSelecting)
        // 分栏时列表不占满整页，系统不会在往下拉时把搜索框带出来，直接放在顶栏里
        .searchable(text: $filter, placement: isSplit ? .toolbar : .navigationBarDrawer(displayMode: .automatic), prompt: header.listsEpisodes ? "在列表里找" : "歌名、歌手或歌词")
        // 默认搜索时会把顶栏收起来，多选的“全选”和“完成”就按不到了
        .searchPresentationToolbarBehavior(.avoidHidingContent)
        .toolbar { if isSelecting { selectionToolbar } }
        .toolbar { if !isSelecting, !isFiltering, let place { ToolbarItemGroup(placement: .topBarTrailing) { ModBarButtons(bar: place.bar, about: place.about) } } }
        .modifier(CurationEntry(songs: curable, isHidden: isSelecting || isFiltering))
        // 底下换成批量操作，不和页签、迷你播放器叠三层
        .toolbarVisibility(isSelecting && sizeClass != .regular ? .hidden : .automatic, for: .tabBar)
        .overlay(alignment: .bottom) { if isSelecting { selectionBar } }
        .sheet(isPresented: .init(get: { inserting != nil }, set: { if !$0 { inserting = nil } })) {
            MoveSheet(songs: songs, picked: inserting ?? []) { position in
                editing?.insert?(listing.lines.map(\.id).filter { inserting?.contains($0) ?? false }, position)
                stopSelecting()
            }
        }
        .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top > (isWide ? coverSide - 20 : 270) } action: { _, past in
            withAnimation(Motion.snappy) { showsTitle = past }
        }
        .onChange(of: content.value, initial: true) { _, list in
            readContent()
            show(arranged)
            curable = listsFiles ? CurableSongs(files: list ?? []) : CurableSongs(list ?? [], inPlaylist: playlist != 0)
            if songs.isEmpty { stopSelecting() }
        }
        .onChange(of: order) { withAnimation(Motion.gentle) { show(arranged) } }
        // 平台列表不会因为改了歌名就重新载入，存好或还原以后在这里跟着变
        .onChange(of: app.libraryRevision) {
            readContent()
            let next = arranged
            if next != songs { withAnimation(Motion.gentle) { show(next) } }
        }
        .task(id: Arrangement(edition: edition, revision: arranging)) { await askMods() }
        .task(id: header.covers.first) { await loadPalette() }
    }

    private struct Arrangement: Equatable { let edition: Int; let revision: Int32 }

    /// 有没有模组要整理这一页。下载、历史这些不是歌单，不问
    private var arranging: Int32 { playlist != 0 || source != nil ? app.mods.arranging.playlists : 0 }

    private func readContent() {
        let next = app.core.asSaved(songs: content.value ?? [])
        if next != own { (own, edition) = (next, edition + 1) }
    }

    /// 内容变了而模组还没答完时，仍是上一次整理好的样子，只去掉已经不在的，不来回闪
    private var arranged: [Song] {
        guard arranging != 0, let modded else { return order.sort(own) }
        let kept = Set(own.map(\.key))
        return order.sort(modded.filter { kept.contains($0.key) })
    }

    private func askMods() async {
        var answer: [Song]?
        if arranging != 0, !own.isEmpty {
            let lists = app.mods.core.lists
            answer = if let source { try? await lists.playlist(ref: source, songs: own) } else { try? await lists.localPlaylist(id: playlist, title: header.title, songs: own) }
        }
        guard !Task.isCancelled, answer != nil || modded != nil else { return }
        modded = answer
        let next = arranged
        if next != songs { withAnimation(Motion.gentle) { show(next) } }
    }

    // MARK: 顶部

    /// 模组在这一页放东西时，告诉它看的是哪个歌单、专辑或歌手
    private var place: ModSpot? {
        if let spot { return spot }
        if let source { return ModSpot(source, mods: app.mods.core) }
        // 歌还没读出来时先不放，不然脚本拿到的是 0 首
        guard playlist != 0, let loaded = content.value else { return nil }
        return ModSpot(bar: .playlist, about: .companion.playlist(id: playlist, title: header.title, songCount: Int32(loaded.count)))
    }

    private var cover: some View {
        let side = coverSide
        return MosaicCover(covers: header.covers, size: side, cornerRadius: header.isRound ? side / 2 : 14, symbol: header.symbol)
            .shadow(color: .black.opacity(0.22), radius: 22, y: 12)
    }

    @ViewBuilder
    private var modCards: some View {
        if !isSelecting, !isFiltering, let place, app.mods.cards[place.bar]?.isEmpty == false { ModCards(bar: place.bar, about: place.about, spacing: 18).environment(\.pageInset, 0) }
    }

    /// 横屏时左边那一栏，不跟着歌一起滑走。简介很长或者字很大时自己能滑
    private var panel: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                // 找歌时封面让开，按钮才不会被键盘挡住
                if !isFiltering { cover.frame(maxWidth: .infinity) }
                titles.multilineTextAlignment(.leading)
                // 选了几首写在这里。顶栏里有搜索框，写在标题上会多占一行，把歌往下推
                if isSelecting { chip("checkmark.circle", Text("已选 \(selection.count) 首"), isOn: true) } else if !isFiltering { chips }
                buttons(isFiltering ? shown.map(\.song) : songs)
                modCards
            }
            .padding(.horizontal, 20)
            .padding(.top, 8)
            .padding(.bottom, 24)
        }
        .scrollBounceBehavior(.basedOnSize)
        .scrollIndicators(.hidden)
    }

    @ViewBuilder
    private var top: some View {
        if isWide {
            HStack(alignment: .bottom, spacing: 28) {
                cover
                VStack(alignment: .leading, spacing: 14) {
                    titles.multilineTextAlignment(.leading)
                    chips
                    buttons(songs).frame(maxWidth: 460, alignment: .leading)
                }
                Spacer(minLength: 0)
            }
            .padding(.vertical, 12)
        } else {
            VStack(spacing: 14) {
                cover
                titles.multilineTextAlignment(.center)
                chips
                buttons(songs).frame(maxWidth: 460)
            }
            .frame(maxWidth: .infinity)
        }
    }

    private var titles: some View {
        VStack(alignment: layout == .narrow ? .center : .leading, spacing: 5) {
            Text(header.title).font(.title2.weight(.bold)).lineLimit(3)
            if !header.subtitle.isEmpty { Text(header.subtitle).font(.subheadline).foregroundStyle(.secondary) }
            if !header.description.isEmpty {
                Text(header.description)
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .lineLimit(showsDescription ? nil : 2)
                    .onTapGesture { withAnimation(Motion.gentle) { showsDescription.toggle() } }
                    .padding(.top, 2)
            }
        }
    }

    private var chips: some View {
        // 字很大或者地方窄时一行放不下几个，换行排
        let row = typeSize.isAccessibilitySize || isSplit ? AnyLayout(FlowLayout(isCentered: layout == .narrow)) : AnyLayout(HStackLayout(spacing: 8))
        return row {
            if !songs.isEmpty {
                if more == nil { chip("clock", Text(listeningTime(listing.durationMs))) }
                // 播客有几期没有音频，列不出来，总数照平台说的写
                let count = more == nil && (!header.listsEpisodes || header.songCount == 0) ? songs.count : header.songCount
                if count > 0 { chip(header.listsEpisodes ? "mic" : "music.note", header.listsEpisodes ? Text("共 \(count) 期") : Text("\(count) 首")) }
                // 播放和多选只算已经载入的，更新了很多年的播客差得多
                if more != nil, header.listsEpisodes, count > songs.count { chip("arrow.down.to.line", Text("已载入 \(songs.count) 期")) }
            }
            if let count = header.playCount, count > 0 { chip("play.fill", Text(count == 1 ? "播放 1 次" : "播放 \(compactCount(count)) 次")) }
            if let sorting, let label = sorting.label { Button(action: sorting.open) { chip(sorting.isDescending ? "arrow.down" : "arrow.up", Text(label), isOn: true) }.buttonStyle(.plain) }
        }
        .lineLimit(typeSize.isAccessibilitySize ? 2 : 1)
        .minimumScaleFactor(0.8)
    }

    private func chip(_ symbol: String, _ text: Text, isOn: Bool = false) -> some View {
        // 列表里的 Label 会给图标留一整列，间距太宽
        HStack(spacing: 5) {
            Image(systemName: symbol).imageScale(.small).accessibilityHidden(true)
            text
        }
        .font(.caption.weight(.medium).monospacedDigit())
        .foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
        .padding(.horizontal, 11)
        .padding(.vertical, 6)
        .background(isOn ? AnyShapeStyle(.tint.opacity(0.13)) : AnyShapeStyle(.fill.quaternary), in: .capsule)
    }

    @ViewBuilder
    private func buttons(_ songs: [Song]) -> some View {
        // 只有专辑没有歌的歌手页，几个按钮都用不上
        if case .ready(let list) = content, list.isEmpty {
            // 没有歌可放，只留下管这张列表的操作
            if Actions.self != EmptyView.self, !isFiltering {
                Menu { actions } label: { CircleGlyph(symbol: "ellipsis") }.buttonStyle(.borderless).accessibilityLabel("更多操作").padding(.top, 2)
            }
        } else if !songs.isEmpty || isFiltering || emptyText != nil { playButtons(songs).disabled(isAwaitingResults) }
    }

    @ViewBuilder
    private func emptiness(_ text: LocalizedStringKey) -> some View {
        if let emptyAction {
            ContentUnavailableView {
                Label("这里还没有歌", systemImage: header.symbol)
            } description: { Text(text) } actions: {
                // 这里的 Label 会被当成占位图，只剩一个没有字的圆
                Button(action: emptyAction.run) {
                    HStack(spacing: 7) {
                        Image(systemName: emptyAction.symbol)
                        Text(emptyAction.title)
                    }
                    .font(.body.weight(.semibold))
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.capsule)
            }
        } else { ContentUnavailableView(text, systemImage: header.symbol) }
    }

    private func playButtons(_ songs: [Song]) -> some View {
        Group {
            if isSplit {
                // 一栏里放不下五个，播放单独一行，其余四个在下面平分
                VStack(spacing: 12) {
                    playAll(songs)
                    HStack(spacing: 0) {
                        Group {
                            shuffleAll(songs)
                            tools(songs)
                        }
                        .frame(maxWidth: .infinity)
                    }
                }
            } else if typeSize.isAccessibilitySize {
                // 字很大时播放单独一行，和四个圆按钮挤在一起看不全
                VStack(spacing: 12) {
                    playAll(songs)
                    HStack(spacing: 10) {
                        shuffleAll(songs)
                        tools(songs)
                        Spacer(minLength: 0)
                    }
                }
            } else {
                HStack(spacing: 10) {
                    shuffleAll(songs)
                    playAll(songs)
                    tools(songs)
                }
            }
        }
        // 菜单和圆按钮挤在一行里，不指定样式时点一下会触发整行
        .buttonStyle(.borderless)
        .disabled(songs.isEmpty || isSelecting)
        .padding(.top, 2)
    }

    private func shuffleAll(_ songs: [Song]) -> some View { CircleButton("随机播放", symbol: "shuffle") { app.player.shuffle(songs, playlist: playlist, from: source) } }

    private func playAll(_ songs: [Song]) -> some View {
        PillButton(more == nil ? "全部播放" : "播放", symbol: "play.fill", isProminent: true) { app.player.play(songs, playlist: playlist, from: source) }.frame(maxWidth: .infinity)
    }

    /// 排序、多选和更多
    private func tools(_ songs: [Song]) -> some View {
        Group {
            if let sorting {
                Button(action: sorting.open) { CircleGlyph(symbol: "arrow.up.arrow.down", isOn: sorting.label != nil) }
                    .buttonStyle(.pressable)
                    .accessibilityLabel("排序")
            } else {
                let choices = SongOrder.allCases.filter { $0 != .file || listing.hasFiles }
                Menu {
                    Picker("排序", selection: $order) { ForEach(choices) { Text($0.title).tag($0) } }
                } label: { CircleGlyph(symbol: "arrow.up.arrow.down", isOn: order != .original) }
                    .accessibilityLabel("排序")
            }
            CircleButton("多选", symbol: "checklist") {
                // 筛选完接着多选时键盘会挡住下面的操作
                UIApplication.shared.hideKeyboard()
                withAnimation(Motion.snappy) { isSelecting = true }
            }
            Menu {
                Button("接下来播放", systemImage: "text.line.first.and.arrowtriangle.forward") { app.playNext(songs) }
                Button("加到播放列表末尾", systemImage: "text.append") { app.enqueue(songs) }
                // 后面还有没载入的，说清楚只算已经载入的这些
                Button(more == nil ? "全部添加到歌单…" : "添加已载入的 \(songs.count) 首到歌单…", systemImage: "text.badge.plus") { router.addingToPlaylist = AddRequest(songs: songs) }
                Button(more == nil ? "全部下载" : "下载已载入的 \(songs.count) 首", systemImage: "arrow.down.circle") { app.download(songs) }
                Button("预处理…", systemImage: "clock.badge.checkmark") { router.preparing = PrepareRequest(songs: songs) }
                // 这些管的是整张列表，搜着的时候放在一起，会以为只动找到的几首
                if !isFiltering {
                    actions
                    if app.mods.hasMenu { ModMenuSection(about: place?.about) }
                }
            } label: { CircleGlyph(symbol: "ellipsis") }
                .accessibilityLabel("更多操作")
        }
    }

    // MARK: 列表

    private var words: String { filter.trimmingCharacters(in: .whitespaces) }

    private var shown: [Listing.Line] { found.map { $0.lines + sung } ?? listing.lines }

    /// 载入好了，也没有自己的一句“这里是空的”
    private var hasNothingElseToSay: Bool {
        if case .ready(let list) = content { !list.isEmpty || emptyText == nil } else { false }
    }

    @ViewBuilder
    private func rows(_ shown: [Listing.Line]) -> some View {
        // 筛选、换了排序或者模组整理过时，行号和原列表对不上，不能拖动
        let move: ((IndexSet, Int) -> Void)? = !isFiltering && order == .original && arranging == 0 && sorting?.label == nil && isSelecting && editing?.move != nil ? { source, target in
            var keys = listing.lines.map(\.id)
            keys.move(fromOffsets: source, toOffset: target)
            editing?.move?(keys)
        } : nil
        if discs.count == songs.count, !isFiltering, order == .original, arranging == 0 {
            ForEach(Array(Set(discs)).sorted(), id: \.self) { disc in
                titleRow(.init(text: "第 \(disc) 碟")).listRowBackground(Color.clear)
                ForEach(shown.filter { discs[$0.index] == disc }) { row($0) }
            }
        } else {
            ForEach(shown) { row($0, isFirst: $0.id == shown.first?.id) }.onMove(perform: move)
        }
    }

    private func row(_ line: Listing.Line, isFirst: Bool = false) -> some View {
        SongRow(
            song: line.song, number: line.index + 1, showsCover: showsCovers, detail: details[line.id], showsDuration: true,
            isEpisode: header.listsEpisodes, note: notes[line.id], lyric: sungLines[line.id], isSelecting: isSelecting
        ) {
            app.player.play(songs, at: line.index, playlist: playlist, from: source)
        }
        .onAppear { rowMoved(line.id, isVisible: true) }
        .onDisappear { rowMoved(line.id, isVisible: false) }
        .listRowInsets(.init(top: 7, leading: 14, bottom: 7, trailing: 8))
        // 分栏时第一首上面没有东西，不用隔开
        .listRowSeparator(isSplit && isFirst ? .hidden : .automatic, edges: .top)
        .listRowBackground(Rectangle().fill(isSelecting && selection.contains(line.id) ? AnyShapeStyle(.tint.opacity(0.12)) : AnyShapeStyle(.clear)))
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            // 不标成 destructive：那样系统会先把行抹掉，删文件还要确认一次，取消后行会跳回来
            if let editing { Button(editing.removeTitle, systemImage: "minus.circle") { editing.remove(Removal(songs: [line.song])) }.tint(.red) }
        }
    }

    private var lyricStatus: some View {
        LyricSearchStatus(finder: lyrics, isListed: true)
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
            .selectionDisabled()
            .moveDisabled(true)
            .deleteDisabled(true)
    }

    private func titleRow(_ title: SongsTitle) -> some View {
        SectionTitle(title.text) { if let all = title.all { Button { router.open(all) } label: { Text("查看全部").easyToTap() }.buttonStyle(.borderless) } }
            .listRowInsets(.init(top: 14, leading: 0, bottom: 6, trailing: 0))
            .listRowSeparator(.hidden)
            .selectionDisabled()
            .moveDisabled(true)
            .deleteDisabled(true)
    }

    /// 露出来就取下一页；取完还露着，说明一屏没填满，接着取。筛选时也往后找，找过十页先停下来，免得一口气把平台问烦了
    private func footer(_ more: MoreSongs) -> some View {
        Group {
            if more.hasFailed {
                Button("后面的没有载入，点这里重试", action: more.load).font(.subheadline)
            } else if more.isBarren || !words.isEmpty && more.page >= searchedFrom + 10 {
                Button("已找过 \(songs.count) 条，继续往后找") {
                    searchedFrom = more.page
                    if more.isBarren { more.load() }
                }
                .font(.subheadline)
            } else {
                HStack(spacing: 10) {
                    ProgressView()
                    if !words.isEmpty { Text("正在往后找，已找过 \(songs.count) 条").font(.footnote.monospacedDigit()).foregroundStyle(.secondary) }
                }
                .task(id: more.page) {
                    // 有的模组当场就给下一页。同一帧里页码连变两次，系统会漏掉一次，就再也不往后取了
                    guard (try? await Task.sleep(for: .milliseconds(20))) != nil else { return }
                    more.load()
                }
            }
        }
        .buttonStyle(.borderless)
        .frame(maxWidth: .infinity, minHeight: 44)
        .listRowSeparator(.hidden)
        .selectionDisabled()
        .moveDisabled(true)
        .deleteDisabled(true)
    }

    // MARK: 多选

    private func stopSelecting() {
        withAnimation(Motion.snappy) { isSelecting = false }
        selection = []
    }

    /// 等结果的时候又多选了别的，就接着选
    private func finishSelecting(_ songs: [Song]) { if songs.include(selection) { stopSelecting() } }

    @ToolbarContentBuilder
    private var selectionToolbar: some ToolbarContent {
        ToolbarItem(placement: .topBarLeading) {
            // 筛选过的列表只选看得见的，藏起来的不能跟着被移除
            let shown = Set(shown.map(\.id))
            let isAll = !shown.isEmpty && shown.isSubset(of: selection)
            Button(isAll ? "取消全选" : "全选") { if isAll { selection.subtract(shown) } else { selection.formUnion(shown) } }.disabled(shown.isEmpty || isAwaitingResults)
        }
        // 分栏时右边是搜索框，放那边会被收进“…”里
        ToolbarItem(placement: isSplit ? .topBarLeading : .topBarTrailing) { Button("完成") { stopSelecting() } }
    }

    private var selectionBar: some View {
        let picked = listing.lines.filter { selection.contains($0.id) }.map(\.song)
        return BatchBar(songs: picked, canFavorite: playlist != LocalPlaylist.favoritesId, height: $barHeight, onDone: finishSelecting) {
            if editing?.insert != nil, arranging == 0, sorting?.label == nil, picked.count < songs.count {
                BatchButton("插入到…", symbol: "arrow.up.and.down.text.horizontal") { inserting = selection }
            }
            if let editing {
                BatchButton(editing.removeTitle, symbol: "minus.circle", role: .destructive) {
                    editing.remove(Removal(songs: picked) { finishSelecting(picked) })
                }
            }
        }
    }

    // MARK: 颜色

    /// 页面顶部一层很淡的封面颜色
    private var glow: some View {
        LinearGradient(colors: [(palette?.accent ?? .clear).opacity(0.3), .clear], startPoint: .top, endPoint: .bottom)
            .frame(height: 440)
            .ignoresSafeArea()
            .animation(.smooth(duration: 0.7), value: palette)
    }

    private func loadPalette() async {
        guard let cover = header.covers.first, let image = await ImagePipeline.shared.image(cover, pixels: 160) else { return }
        palette = await Palette.extract(from: image)
    }
}

extension TrackListPage where Extra == EmptyView {
    init(
        header: Header, content: Loadable<[Song]>, playlist: Int64 = 0, showsCovers: Bool = true, discs: [Int] = [], emptyText: LocalizedStringKey? = "这里还没有歌",
        emptyAction: EmptyAction? = nil, retry: @escaping () -> Void, editing: Editing? = nil, sorting: Sorting? = nil, spot: ModSpot? = nil, @ViewBuilder actions: () -> Actions
    ) {
        self.init(
            header: header, content: content, playlist: playlist, spot: spot, showsCovers: showsCovers, discs: discs, emptyText: emptyText, emptyAction: emptyAction, retry: retry,
            editing: editing, sorting: sorting, actions: actions, extra: { EmptyView() }
        )
    }
}

extension TrackListPage where Actions == EmptyView, Extra == EmptyView {
    init(
        header: Header, content: Loadable<[Song]>, playlist: Int64 = 0, showsCovers: Bool = true, emptyText: LocalizedStringKey? = "这里还没有歌",
        emptyAction: EmptyAction? = nil, retry: @escaping () -> Void, editing: Editing? = nil, sorting: Sorting? = nil, spot: ModSpot? = nil
    ) {
        self.init(
            header: header, content: content, playlist: playlist, spot: spot, showsCovers: showsCovers, emptyText: emptyText, emptyAction: emptyAction, retry: retry,
            editing: editing, sorting: sorting, actions: { EmptyView() }, extra: { EmptyView() }
        )
    }
}

/// 列着的歌，和每次重画都要用到的几样东西。这些要一首首去 Kotlin 那边取，几千首时取一遍就占掉好几毫秒，所以换了歌才取
private struct Listing {
    struct Line: Identifiable {
        let id: String
        let index: Int
        let song: Song
    }

    /// 每换一批歌就是新的一版
    let id = UUID()
    let songs: [Song]
    let lines: [Line]
    let durationMs: Int64
    let hasFiles: Bool

    init(_ songs: [Song]) {
        self.songs = songs
        lines = songs.enumerated().map { Line(id: $1.key, index: $0, song: $1) }
        durationMs = songs.reduce(0) { $0 + $1.durationMs }
        hasFiles = songs.contains { $0.relativePath != nil }
    }
}

/// 屏幕上有哪几行。只在滚动时记，不触发重画
private final class VisibleRows {
    var keys: Set<String> = []
}

/// 回到正在播放的那一行
private struct LocateButton: View {
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: "scope").font(.system(size: 17, weight: .semibold)).frame(width: 44, height: 44).contentShape(.circle)
        }
        .buttonStyle(.pressable)
        .glassSurface(in: .circle)
        .padding(.trailing, 18)
        .padding(.bottom, 14)
        .transition(.scale(scale: 0.7).combined(with: .opacity))
        .accessibilityLabel("回到正在播放")
    }
}

struct PillButton: View {
    private let title: LocalizedStringKey
    private let symbol: String
    private let isProminent: Bool
    private let action: () -> Void
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.onAccent) private var onAccent

    init(_ title: LocalizedStringKey, symbol: String, isProminent: Bool = false, action: @escaping () -> Void) {
        self.title = title
        self.symbol = symbol
        self.isProminent = isProminent
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Image(systemName: symbol).accessibilityHidden(true)
                Text(title)
            }
            .font(.subheadline.weight(.semibold))
            .lineLimit(1)
            .minimumScaleFactor(0.5)
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity)
            .frame(height: 44)
            .foregroundStyle(isProminent ? AnyShapeStyle(onAccent) : AnyShapeStyle(.tint))
            .background { Capsule().fill(isProminent ? AnyShapeStyle(.tint) : AnyShapeStyle(.fill.tertiary)) }
            .contentShape(.capsule)
        }
        .buttonStyle(.pressable(0.95))
        .opacity(isEnabled ? 1 : 0.45)
    }
}

/// 只有图标的圆按钮，和主按钮排在一行
struct CircleButton: View {
    private let title: LocalizedStringKey
    private let symbol: String
    private let action: () -> Void

    init(_ title: LocalizedStringKey, symbol: String, action: @escaping () -> Void) {
        self.title = title
        self.symbol = symbol
        self.action = action
    }

    var body: some View {
        Button(action: action) { CircleGlyph(symbol: symbol) }
            .buttonStyle(.pressable)
            .accessibilityLabel(title)
    }
}

private struct CircleGlyph: View {
    let symbol: String
    var isOn = false
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: 16, weight: .semibold))
            // 菜单里的 .primary 会跟着主题色走，要直接指定颜色
            .foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(Color.primary))
            .frame(width: 44, height: 44)
            .background(Color(.tertiarySystemFill), in: .circle)
            .contentShape(.circle)
            .opacity(isEnabled ? 1 : 0.45)
    }
}

extension [Song] {
    /// 选中的都在这些歌里。已经退出过多选时什么都没选着，不算
    func include(_ selection: Set<String>) -> Bool { !selection.isEmpty && selection.isSubset(of: map(\.key)) }
}

/// 多选时底下的操作，前几样哪里都有，其余的由页面自己加
struct BatchBar<Extra: View>: View {
    let songs: [Song]
    var canFavorite = true
    /// 按钮多时排成两行，列表底下要让出这么高
    @Binding var height: CGFloat
    /// 做成了才调用，带着做完的那些歌
    let onDone: ([Song]) -> Void
    @ViewBuilder let extra: Extra
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router

    var body: some View {
        BatchLayout {
            BatchButton("接着放", symbol: "text.line.first.and.arrowtriangle.forward") { if app.playNext(songs) { onDone(songs) } }
            BatchButton("加入队列", symbol: "text.append") { if app.enqueue(songs) { onDone(songs) } }
            BatchButton("加到歌单", symbol: "text.badge.plus") { router.addingToPlaylist = AddRequest(songs: songs) { onDone(songs) } }
            BatchButton("下载歌曲", symbol: "arrow.down.circle") {
                app.download(songs)
                onDone(songs)
            }
            if canFavorite { BatchButton("加入收藏", symbol: "heart") { app.favorite(songs) { onDone(songs) } } }
            BatchButton("预处理", symbol: "clock.badge.checkmark") { router.preparing = PrepareRequest(songs: songs) { onDone(songs) } }
            extra
            // 有几千首时只拿前两首看看有没有对得上的操作
            if app.mods.hasMenu, !songs.isEmpty, !app.mods.core.menu(about: app.mods.core.about(songs: Array(songs.prefix(2)))).isEmpty {
                Menu { ModMenuSection(about: app.mods.core.about(songs: songs)) } label: { BatchFace("模组", symbol: "puzzlepiece.extension") }
            }
        }
        .opacity(songs.isEmpty ? 0.35 : 1)
        .animation(.snappy, value: songs.isEmpty)
        .padding(.vertical, 8)
        .padding(.horizontal, 6)
        .frame(maxWidth: 500)
        .glassSurface(in: .rect(cornerRadius: 24, style: .continuous))
        .padding(.horizontal, 20)
        .padding(.bottom, 10)
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        .disabled(songs.isEmpty)
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}

struct BatchButton: View {
    private let title: LocalizedStringKey
    private let symbol: String
    private let role: ButtonRole?
    private let action: () -> Void

    init(_ title: LocalizedStringKey, symbol: String, role: ButtonRole? = nil, action: @escaping () -> Void) {
        self.title = title
        self.symbol = symbol
        self.role = role
        self.action = action
    }

    var body: some View {
        Button(role: role, action: action) { BatchFace(title, symbol: symbol, role: role) }.buttonStyle(.pressable)
    }
}

private struct BatchFace: View {
    private let title: LocalizedStringKey
    private let symbol: String
    private let role: ButtonRole?
    @Environment(\.dynamicTypeSize) private var typeSize

    init(_ title: LocalizedStringKey, symbol: String, role: ButtonRole? = nil) { (self.title, self.symbol, self.role) = (title, symbol, role) }

    var body: some View {
        VStack(spacing: 5) {
            Image(systemName: symbol).font(.system(size: 18, weight: .medium)).frame(height: 22)
            Text(title).font(.caption2).lineLimit(typeSize.isAccessibilitySize ? 2 : 1).minimumScaleFactor(0.6).multilineTextAlignment(.center)
        }
        .foregroundStyle(role == .destructive ? AnyShapeStyle(.red) : AnyShapeStyle(.primary))
        .frame(maxWidth: .infinity)
        .contentShape(.rect)
    }
}
