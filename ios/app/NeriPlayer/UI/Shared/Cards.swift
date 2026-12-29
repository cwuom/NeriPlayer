import NeriCore
import SwiftUI

struct SectionTitle<Accessory: View>: View {
    private let title: Text
    /// 能点开，标题后面带一个箭头
    private let opens: Bool
    private let accessory: Accessory
    @Environment(\.pageInset) private var inset

    init(_ title: LocalizedStringKey, @ViewBuilder accessory: () -> Accessory = { EmptyView() }) {
        self.init(Text(title), accessory: accessory)
    }

    init(_ title: Text, opens: Bool = false, @ViewBuilder accessory: () -> Accessory = { EmptyView() }) {
        self.title = title
        self.opens = opens
        self.accessory = accessory()
    }

    var body: some View {
        Group {
            if Accessory.self == EmptyView.self {
                HStack(spacing: 0) {
                    heading
                    Spacer(minLength: 0)
                }
            } else {
                // 一行放不下时右边的按钮挪到标题下面，不把标题挤成好几行
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline) {
                        heading
                        Spacer()
                        aside
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        heading
                        aside
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
        .padding(.horizontal, inset)
    }

    private var heading: some View {
        HStack(alignment: .firstTextBaseline, spacing: 6) {
            title.font(.title3.weight(.bold)).accessibilityAddTraits(.isHeader)
            if opens { Image(systemName: "chevron.forward").font(.subheadline.weight(.bold)).foregroundStyle(.secondary).accessibilityHidden(true) }
        }
    }

    private var aside: some View { accessory.font(.subheadline.weight(.medium)).oneLine() }
}

extension EnvironmentValues {
    /// 这一份只拿来量尺寸，不会显示出来。封面不用载入，也不能当成放大动画的起点
    @Entry var isMeasuring = false
}

extension View {
    /// 看不见、读屏也读不到，只占地方
    func measuring() -> some View { environment(\.isMeasuring, true).hidden() }
}

/// 横向滑动的一排，左右留边、停在整张卡片上。`tail` 接在最后一张后面
struct Rail<Item, ID: Hashable, Card: View, Sample: View, Tail: View>: View {
    private let items: [Item]
    private let id: KeyPath<Item, ID>
    private let spacing: CGFloat
    /// 名字有的一行有的两行，卡片高矮不一样时给出每张的字数，字越多的越高
    private let words: ((Item) -> Int)?
    private let card: (Item) -> Card
    private let sample: (Item) -> Sample
    private let tail: Tail
    @Environment(\.pageInset) private var inset

    /// `sample` 和卡片一样高，只拿来量，用不着带上按钮和菜单
    init(
        _ items: some Sequence<Item>, id: KeyPath<Item, ID>, spacing: CGFloat = 14, words: ((Item) -> Int)? = nil,
        @ViewBuilder card: @escaping (Item) -> Card, @ViewBuilder sample: @escaping (Item) -> Sample, @ViewBuilder tail: () -> Tail = { EmptyView() }
    ) {
        (self.items, self.id, self.spacing, self.words) = (Array(items), id, spacing, words)
        (self.card, self.sample, self.tail) = (card, sample, tail())
    }

    var body: some View {
        if items.isEmpty {
            // 还没有卡片可以量，只有载入或重试那一格，照它自己的高度来
            ScrollView(.horizontal) { HStack { tail } }.modifier(RailScroll(inset: inset))
        } else {
            // 横向的懒加载列表放在竖着的懒加载列表里，第一次排版时常常报零高度，整排都看不见，之后又把下面的内容顶开。先按卡片的真实高度占好地方
            ZStack { ForEach(tallest, id: id, content: sample) }.measuring().frame(maxWidth: .infinity).overlay {
                ScrollView(.horizontal) {
                    LazyHStack(alignment: .top, spacing: spacing) {
                        ForEach(items, id: id, content: card)
                        tail
                    }
                    .scrollTargetLayout()
                    .frame(maxHeight: .infinity, alignment: .top)
                }
                .scrollTargetBehavior(.viewAligned)
                .modifier(RailScroll(inset: inset))
            }
        }
    }

    /// 整排都量太费，只量字最多的几张
    private var tallest: [Item] {
        guard let words else { return Array(items.prefix(1)) }
        guard items.count > 8 else { return items }
        return items.map { (item: $0, words: words($0)) }.sorted { $0.words > $1.words }.prefix(8).map(\.item)
    }
}

extension Rail where Sample == Card {
    init(
        _ items: some Sequence<Item>, id: KeyPath<Item, ID>, spacing: CGFloat = 14, words: ((Item) -> Int)? = nil,
        @ViewBuilder card: @escaping (Item) -> Card, @ViewBuilder tail: () -> Tail = { EmptyView() }
    ) {
        self.init(items, id: id, spacing: spacing, words: words, card: card, sample: card, tail: tail)
    }
}

private struct RailScroll: ViewModifier {
    let inset: CGFloat

    func body(content: Content) -> some View {
        content.contentMargins(.horizontal, inset, for: .scrollContent).scrollIndicators(.hidden).scrollClipDisabled()
    }
}

/// 估一张卡片的字有多少，给 `Rail` 挑最高的用。多一行说明的总比名字长一点的高
func cardWords(_ title: String, _ detail: String = "") -> Int {
    // 汉字和假名大约有两个字母宽
    title.unicodeScalars.reduce(detail.isEmpty ? 0 : 1_000) { $0 + ($1.value < 0x1100 ? 1 : 2) }
}

/// 歌单、专辑、歌手的卡片
struct CollectionCard: View {
    let collection: CollectionRef
    let size: CGFloat
    let zoom: Namespace.ID
    private var isArtist: Bool { collection.kind == .artist }

    var body: some View {
        NavigationLink(value: Route.collection(collection)) {
            CollectionFace(collection: collection, size: size) {
                CoverImage(
                    reference: collection.coverUrl, size: size, cornerRadius: isArtist ? size / 2 : 12,
                    symbol: collection.symbol
                )
                .overlay(alignment: .bottomLeading) {
                    if collection.playCount > 0 {
                        Label(compactCount(collection.playCount), systemImage: "play.fill")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 4)
                            .background(.black.opacity(0.42), in: .capsule)
                            .padding(7)
                    }
                }
                .zoomSource(collection.key, in: zoom, cornerRadius: 12)
            }
            .contentShape(.rect)
        }
        .buttonStyle(.pressable(0.95))
        .heldMenu(covers: [collection.coverUrl].compactMap { $0 }, symbol: collection.symbol, isRound: isArtist, title: Text(verbatim: collection.title), detail: Text(verbatim: collection.caption)) {
            CollectionMenu(collection: collection)
        }
    }
}

/// 封面下面接名字和说明。量高度时封面换成一块空的
struct CollectionFace<Cover: View>: View {
    let collection: CollectionRef
    let size: CGFloat
    @ViewBuilder let cover: Cover

    var body: some View {
        let isArtist = collection.kind == .artist
        VStack(alignment: isArtist ? .center : .leading, spacing: 8) {
            cover.frame(width: size, height: size)
            VStack(alignment: isArtist ? .center : .leading, spacing: 2) {
                Text(collection.title).font(.footnote.weight(.medium)).lineLimit(2)
                if !collection.caption.isEmpty { Text(verbatim: collection.caption).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
            }
            .multilineTextAlignment(isArtist ? .center : .leading)
        }
        .frame(width: size, alignment: isArtist ? .center : .leading)
    }
}

extension CollectionFace where Cover == Color {
    /// 只拿来量高度的一份
    init(sample collection: CollectionRef, size: CGFloat) { self.init(collection: collection, size: size) { Color.clear } }
}

/// 长按歌单、专辑、歌手的封面
struct CollectionMenu: View {
    let collection: CollectionRef
    @Environment(AppModel.self) private var app

    var body: some View {
        Button("播放", systemImage: "play") { app.play(collection) }
        if collection.canSave {
            let isSaved = app.savedCollections.contains(collection.key)
            Button(isSaved ? "取消收藏" : "加入收藏", systemImage: isSaved ? "star.slash" : "star") { app.setSaved(collection, !isSaved) }
        }
        Button("复制名称", systemImage: "doc.on.doc") { copyText(collection.title, app: app) }
        if app.mods.core.deeds.canLink(collection: collection) { Button("分享", systemImage: "square.and.arrow.up") { app.mods.share(collection) } }
        if app.mods.hasMenu { ModMenuSection(about: app.mods.core.about(collection: collection)) }
    }
}

extension CollectionRef {
    var words: Int { cardWords(title, caption) }

    /// 名字下面的一行。哔哩哔哩的榜单只给了期数
    var caption: String {
        guard platform == .bilibili, kind == .chart, let issue = Int(subtitle) else { return subtitle }
        return String(localized: "第 \(issue) 期")
    }

    /// 单个视频、云盘这类只属于账号自己的列表没有收藏的意义
    var canSave: Bool {
        switch kind {
        // 播客订阅在网易云的账号里
        case .video, .cloudDrive, .watchLater, .podcast: false
        case .chart: platform == .netease
        case .playlist, .album, .artist: platform != .subsonic && platform != .local
        default: platform == .netease || platform == .bilibili || platform == .youtube
        }
    }
}

/// 每列四首，横向翻动；屏幕宽时并排放几列
struct SongPages: View {
    let songs: [Song]
    /// 只露出前面这么多首
    var most = Int.max
    var isNumbered = false
    /// 点了做什么，不写就从那一首开始放
    var press: ((Int) -> Void)?
    @Environment(AppModel.self) private var app

    private var count: Int { min(songs.count, most) }

    var body: some View {
        ColumnPager(count: (count + 3) / 4, least: 300, spacing: 20) { column in
            VStack(spacing: 12) {
                ForEach((column * 4)..<min(column * 4 + 4, count), id: \.self) { index in
                    SongRow(song: songs[index], number: isNumbered ? index + 1 : nil, isRanked: isNumbered) { if let press { press(index) } else { app.player.play(songs, at: index) } }
                }
            }
        } sample: {
            VStack(spacing: 12) { ForEach(0..<min(4, count), id: \.self) { SongRoom(song: songs[$0]) } }
        }
    }
}

/// 和一行 `SongRow` 一样高
private struct SongRoom: View {
    let song: Song
    @Environment(AppModel.self) private var app

    var body: some View {
        HStack(spacing: 0) {
            Color.clear.frame(width: 48, height: 48)
            VStack(alignment: .leading, spacing: 3) {
                Text(song.title).font(.body).lineLimit(1)
                songSubtitle(song, line: song.blockedReason ?? song.artistLine, isDownloaded: app.downloads.isDownloaded(song))
            }
        }
    }
}

/// 和一张 `FeaturedCard` 一样高：方的封面，下面两行字
struct FeaturedRoom: View {
    var body: some View {
        VStack(spacing: 0) {
            Color.clear.aspectRatio(1, contentMode: .fit)
            // 按真的字号留出高度，系统字体调大了也一样高
            VStack(spacing: 2) { Text(verbatim: " ").font(.footnote.weight(.semibold)); Text(verbatim: " ").font(.caption) }.hidden().frame(maxWidth: .infinity, minHeight: 54)
        }
    }
}

/// 一张 `CollectionCard` 最高能有多高：方的封面，两行名字，一行说明
struct CardRoom: View {
    let size: CGFloat

    var body: some View {
        VStack(spacing: 8) {
            Color.clear.frame(width: size, height: size)
            VStack(spacing: 2) {
                Text(verbatim: "\n").font(.footnote.weight(.medium))
                Text(verbatim: " ").font(.caption)
            }
        }
        .hidden()
    }
}

struct ShelfPlaceholder: View {
    let look: ShelfId.Look
    @Environment(\.pageInset) private var inset

    var body: some View {
        Group {
            switch look {
            // 列宽要按屏幕算，和真的那一排用同一套，不然载入以后会把下面顶开
            case .featured: ColumnPager(count: 6, least: 150, spacing: 12, keepsHeight: true) { _ in VStack(spacing: 12) { tile; tile } }.allowsHitTesting(false).modifier(Breathing())
            default: single.padding(.horizontal, inset).clipped()
            }
        }
        .accessibilityHidden(true)
    }

    @ViewBuilder
    private var single: some View {
        switch look {
        // 下面空出页码点的位置
        case .songs: VStack(spacing: 12) { SkeletonRows(count: 4) }.padding(.bottom, 18)
        case .charts: row(spacing: 12) { block(18).frame(width: 296, height: 118) }
        case .playlists, .featured: row(spacing: 12) { tile.frame(width: 150) }
        case .artists: row(spacing: 16) { CardRoom(size: 88).overlay(alignment: .top) { VStack(spacing: 12) { Circle().fill(.fill.tertiary).frame(width: 88, height: 88); line(56) } } }
        case .cards: row(spacing: 14) { CardRoom(size: 148).overlay(alignment: .topLeading) { VStack(alignment: .leading, spacing: 12) { block(12).frame(width: 148, height: 148); line(110) } } }
        }
    }

    private var tile: some View { FeaturedRoom().background { block(16) } }

    private func block(_ radius: CGFloat) -> some View { RoundedRectangle(cornerRadius: radius, style: .continuous).fill(.fill.tertiary) }
    private func line(_ width: CGFloat) -> some View { Capsule().fill(.fill.quaternary).frame(width: width, height: 10) }

    private func row(spacing: CGFloat, @ViewBuilder _ item: () -> some View) -> some View {
        let item = item()
        return HStack(alignment: .top, spacing: spacing) { ForEach(0..<6, id: \.self) { _ in item } }
            .fixedSize()
            .frame(maxWidth: .infinity, alignment: .leading)
            .modifier(Breathing())
    }
}
