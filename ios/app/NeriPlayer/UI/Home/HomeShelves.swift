import NeriCore
import SwiftUI

/// 整个标题都能点，后面带箭头
struct SectionLink: View {
    let title: Text
    let route: Route

    var body: some View {
        NavigationLink(value: route) { SectionTitle(title, opens: true).contentShape(.rect) }.buttonStyle(.pressable(0.98))
    }
}

/// 最近播放的歌，点一下接着听
struct RecentRail: View {
    let songs: [Song]
    @Environment(AppModel.self) private var app
    private static let size: CGFloat = 112

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionLink(title: Text("最近播放"), route: .history)
            Rail(songs, id: \.key, spacing: 13) { song in
                Button { app.player.play([song] + songs.filter { $0.key != song.key }, at: 0) } label: { cover(song) }
                    .buttonStyle(.pressable(0.95))
                    .heldMenu(covers: [song.coverUrl].compactMap { $0 }, title: Text(verbatim: song.title), detail: Text(verbatim: song.artistLine)) { SongMenu(song: song) }
            }
        }
    }

    private func cover(_ song: Song) -> some View {
        let isCurrent = app.player.isCurrent(song)
        return VStack(alignment: .leading, spacing: 8) {
            CoverImage(reference: song.coverUrl, size: Self.size, cornerRadius: 12, symbol: song.symbol)
                .overlay {
                    if isCurrent {
                        RoundedRectangle(cornerRadius: 12, style: .continuous).fill(.black.opacity(0.4))
                        PlayingBars(isActive: app.player.isAdvancing).scaleEffect(1.4)
                    }
                }
            VStack(alignment: .leading, spacing: 2) {
                Text(song.title).font(.footnote.weight(.medium)).foregroundStyle(isCurrent ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary))
                Text(song.artist).font(.caption).foregroundStyle(.secondary)
            }
            .lineLimit(1)
        }
        .frame(width: Self.size, alignment: .leading)
    }
}

/// 最近一个月听得多的歌手，点开是资料库和听歌记录里这位歌手的歌
struct FrequentArtists: View {
    let artists: [ListenedGroup]

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionTitle("你常听的歌手") { NavigationLink(value: Route.listening) { Text("听歌统计") } }
            Rail(artists.prefix(12), id: \.name, spacing: 16) { artist in
                NavigationLink(value: Route.group(kind: .artist, name: artist.name, artist: "", includesHeard: true)) {
                    VStack(spacing: 8) {
                        CoverImage(reference: artist.coverUrl, size: 88, cornerRadius: 44, symbol: "music.microphone")
                        Text(artist.name).font(.footnote.weight(.medium)).lineLimit(1)
                    }
                    .frame(width: 88)
                }
                .buttonStyle(.pressable(0.95))
            }
        }
    }
}

/// 一排推荐。滚到附近才开始加载
struct ShelfSection: View {
    let id: ShelfId
    let model: HomeModel
    let token: String
    let zoom: Namespace.ID
    let retry: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        Group {
            switch model.state(id) {
            case .loading:
                VStack(alignment: .leading, spacing: 12) {
                    SectionTitle(Text(id.title))
                    ShelfPlaceholder(look: id.look)
                }
            case .ready(let shelf) where shelf.songs.isEmpty && shelf.collections.isEmpty: EmptyView()
            case .ready(let shelf):
                VStack(alignment: .leading, spacing: 12) {
                    heading
                    content(shelf)
                }
                .transition(.opacity)
            case .failed(let kind): ShelfFailure(kind: kind, retry: retry)
            }
        }
        .task(id: token) { await model.load(id, token: token, from: app.core) }
    }

    @ViewBuilder
    private var heading: some View {
        if id.look == .songs {
            SectionLink(title: Text(id.title), route: .shelf(id))
        } else if id == .youtubePicks {
            SectionLink(title: Text(id.title), route: .youtubeHome)
        } else if id == .recommendedPlaylists {
            SectionTitle(Text(id.title)) { NavigationLink(value: Route.categories) { Text("按分类找") } }
        } else {
            SectionTitle(Text(id.title))
        }
    }

    @ViewBuilder
    private func content(_ shelf: Shelf) -> some View {
        switch id.look {
        case .songs: SongPages(songs: shelf.songs, most: 28, isNumbered: true)
        case .charts: Rail(shelf.collections, id: \.key, spacing: 12) { ChartCard(chart: $0, zoom: zoom) }
        case .artists: CardRail(collections: shelf.collections, size: 88, spacing: 16, zoom: zoom)
        case .featured: FeaturedPages(collections: shelf.collections, zoom: zoom)
        case .playlists: Rail(shelf.collections, id: \.key, spacing: 12) { FeaturedCard(collection: $0, zoom: zoom).frame(width: 150) } sample: { _ in FeaturedRoom().frame(width: 150) }
        case .cards: CardRail(collections: shelf.collections, size: 148, spacing: 14, zoom: zoom)
        }
    }
}

/// 封面下面接名字的一排。名字有的一行有的两行，高度总按最多的算，和载入时的占位一样
struct CardRail: View {
    let collections: [CollectionRef]
    let size: CGFloat
    let spacing: CGFloat
    let zoom: Namespace.ID

    var body: some View {
        Rail(collections, id: \.key, spacing: spacing) { CollectionCard(collection: $0, size: size, zoom: zoom) } sample: { _ in CardRoom(size: size) }
    }
}

/// 没取到的几排共用这一条，重试时一起重来
private struct ShelfFailure: View {
    let kind: ErrorKind
    let retry: () -> Void
    @Environment(\.pageInset) private var inset

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: kind.symbol).font(.title3).foregroundStyle(.secondary).frame(width: 28)
            Text(kind.text).font(.subheadline).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
            Button("重试", action: retry).font(.subheadline.weight(.semibold)).buttonStyle(.bordered).buttonBorderShape(.capsule)
        }
        .padding(16)
        .background(.fill.quaternary, in: .rect(cornerRadius: 18, style: .continuous))
        .padding(.horizontal, inset)
    }
}

/// 推荐歌单：上下两张一列，横着翻
struct FeaturedPages: View {
    let collections: [CollectionRef]
    let zoom: Namespace.ID

    var body: some View {
        let rows = collections.count > 3 ? 2 : 1
        ColumnPager(count: (collections.count + rows - 1) / rows, least: 150, spacing: 12, keepsHeight: true) { column in
            VStack(spacing: 12) {
                ForEach(collections[(column * rows)..<min(collections.count, (column + 1) * rows)], id: \.key) { FeaturedCard(collection: $0, zoom: zoom) }
            }
            .frame(maxHeight: .infinity, alignment: .top)
        } sample: { VStack(spacing: 12) { ForEach(0..<rows, id: \.self) { _ in FeaturedRoom() } } }
    }
}

/// 封面下面接一条毛玻璃似的底，颜色是封面自己的，上面放名字
struct FeaturedCard: View {
    let collection: CollectionRef
    let zoom: Namespace.ID
    @Environment(\.isMeasuring) private var isMeasuring
    @State private var tone = Fetched<CoverTone>()

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous), base = tone.tone(of: isMeasuring ? nil : collection.coverUrl)?.base
        NavigationLink(value: Route.collection(collection)) {
            VStack(spacing: 0) {
                Color.clear.aspectRatio(1, contentMode: .fit).overlay {
                    GeometryReader { CoverImage(reference: collection.coverUrl, size: $0.size.width, cornerRadius: 0, symbol: collection.symbol) }
                }
                VStack(spacing: 2) {
                    Text(collection.title).font(.footnote.weight(.semibold))
                    detail.font(.caption).foregroundStyle(.white.opacity(0.75))
                }
                .lineLimit(1)
                .padding(.horizontal, 10)
                .frame(maxWidth: .infinity, minHeight: 54)
                .background(alignment: .bottom) {
                    if let base { Image(decorative: base, scale: 1).resizable().interpolation(.high).scaledToFill().transition(.opacity) }
                }
                .clipped()
            }
            .foregroundStyle(.white)
            .background(Color(hex: 0x2A2C38))
            .clipShape(shape)
            .overlay { shape.strokeBorder(.primary.opacity(0.08), lineWidth: 0.5) }
            .contentShape(shape)
            .zoomSource(collection.key, in: zoom, cornerRadius: 16)
        }
        .buttonStyle(.pressable(0.96))
        .heldMenu(covers: [collection.coverUrl].compactMap { $0 }, symbol: collection.symbol, title: Text(verbatim: collection.title), detail: Text(verbatim: collection.caption)) {
            CollectionMenu(collection: collection)
        }
    }

    /// 播放量和歌曲数，都没有时写平台给的说明
    private var detail: Text {
        // 没有说明的也空出一行，一排里才一样高
        let words = Text(verbatim: collection.subtitle.isEmpty ? " " : collection.subtitle)
        if collection.kind == .podcast { return words }
        let plays = Text("\(Image(systemName: "play.fill")) \(compactCount(collection.playCount))"), tracks = Text("\(Int(collection.trackCount)) 首")
        return switch (collection.playCount > 0, collection.trackCount > 0) {
        case (true, true): Text("\(plays) · \(tracks)")
        case (true, false): plays
        case (false, true): tracks
        default: words
        }
    }
}

/// 榜单卡片：左边封面，右边前三名，底色从封面里来。平台没给前三名的写多久更新一次，大小不变
struct ChartCard: View {
    let chart: CollectionRef
    let zoom: Namespace.ID
    @Environment(\.isMeasuring) private var isMeasuring
    @State private var tone = Fetched<CoverTone>()

    var body: some View {
        let tint = tone.tone(of: isMeasuring ? nil : chart.coverUrl)?.palette.accent ?? Palette.neutral.accent, shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
        NavigationLink(value: Route.collection(chart)) {
            HStack(spacing: 14) {
                CoverImage(reference: chart.coverUrl, size: 94, cornerRadius: 11, symbol: "chart.bar.fill")
                    .zoomSource(chart.key, in: zoom, cornerRadius: 11)
                VStack(alignment: .leading, spacing: 6) {
                    Text(chart.title).font(.subheadline.weight(.bold)).lineLimit(chart.highlights.isEmpty ? 2 : 1)
                    if chart.highlights.isEmpty, !chart.caption.isEmpty { Text(verbatim: chart.caption).font(.caption).foregroundStyle(.secondary).lineLimit(2) }
                    ForEach(Array(chart.highlights.prefix(3).enumerated()), id: \.offset) { index, line in
                        HStack(alignment: .firstTextBaseline, spacing: 7) {
                            Text(index + 1, format: .number).font(.caption.weight(.bold).monospacedDigit()).foregroundStyle(tint.mix(with: .primary, by: 0.35))
                            Text(line).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
                .lineLimit(1)
                // 卡片高度固定，字再大就叠到外面去了
                .dynamicTypeSize(...DynamicTypeSize.xxLarge)
                Spacer(minLength: 0)
            }
            .padding(12)
            .frame(width: 296, height: 118)
            .background { CoverWash(tint: tint, shape: shape) }
            .contentShape(shape)
        }
        .buttonStyle(.pressable(0.97))
        .heldMenu(covers: [chart.coverUrl].compactMap { $0 }, symbol: chart.symbol, title: Text(verbatim: chart.title), detail: Text(verbatim: chart.caption)) {
            CollectionMenu(collection: chart)
        }
    }
}

/// 从左到右淡下去的一层封面颜色
struct CoverWash<Outline: InsettableShape>: View {
    let tint: Color
    let shape: Outline
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let isDark = scheme == .dark
        ZStack {
            shape.fill(.fill.quaternary)
            shape.fill(LinearGradient(colors: [tint.opacity(isDark ? 0.42 : 0.34), tint.opacity(isDark ? 0.10 : 0.05)], startPoint: .leading, endPoint: .trailing))
            shape.strokeBorder(.primary.opacity(0.07), lineWidth: 0.5)
        }
        .animation(.easeOut(duration: 0.3), value: tint)
    }
}
