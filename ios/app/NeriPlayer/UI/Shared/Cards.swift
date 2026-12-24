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
        HStack(alignment: .firstTextBaseline) {
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                title.font(.title3.weight(.bold)).accessibilityAddTraits(.isHeader)
                if opens { Image(systemName: "chevron.forward").font(.subheadline.weight(.bold)).foregroundStyle(.secondary).accessibilityHidden(true) }
            }
            Spacer()
            accessory.font(.subheadline.weight(.medium))
        }
        .padding(.horizontal, inset)
    }
}

/// 横向滑动的一排，左右留边、停在整张卡片上
struct Rail<Content: View>: View {
    var spacing: CGFloat = 14
    @ViewBuilder let content: Content
    @Environment(\.pageInset) private var inset

    var body: some View {
        ScrollView(.horizontal) {
            LazyHStack(alignment: .top, spacing: spacing) { content }.scrollTargetLayout()
        }
        .scrollTargetBehavior(.viewAligned)
        .contentMargins(.horizontal, inset, for: .scrollContent)
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
    }
}

/// 歌单、专辑、歌手的卡片
struct CollectionCard: View {
    let collection: CollectionRef
    let size: CGFloat
    let zoom: Namespace.ID
    private var isArtist: Bool { collection.kind == .artist }

    var body: some View {
        NavigationLink(value: Route.collection(collection)) {
            VStack(alignment: isArtist ? .center : .leading, spacing: 8) {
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
                VStack(alignment: isArtist ? .center : .leading, spacing: 2) {
                    Text(collection.title).font(.footnote.weight(.medium)).lineLimit(2)
                    if !collection.subtitle.isEmpty { Text(collection.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                }
                .multilineTextAlignment(isArtist ? .center : .leading)
            }
            .frame(width: size, alignment: isArtist ? .center : .leading)
            .contentShape(.rect)
        }
        .buttonStyle(.pressable(0.95))
        .heldMenu(covers: [collection.coverUrl].compactMap { $0 }, symbol: collection.symbol, isRound: isArtist, title: Text(verbatim: collection.title), detail: Text(verbatim: collection.subtitle)) {
            CollectionMenu(collection: collection)
        }
    }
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
    /// 单个视频、云盘这类只属于账号自己的列表没有收藏的意义
    var canSave: Bool {
        switch kind {
        case .video, .cloudDrive, .watchLater: false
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
    @Environment(\.pageInset) private var inset

    private var count: Int { min(songs.count, most) }

    /// 放得下几列就完整露出几列，再留一点边让人知道后面还有
    nonisolated static func columnWidth(in width: CGFloat, inset: CGFloat = 20) -> CGFloat {
        let columns = max(1, ((width - inset * 2) / 340).rounded(.down))
        return (width - inset * 2 - 16 - 16 * (columns - 1)) / columns
    }

    var body: some View {
        // 横向的懒加载列表估出来的高度常常偏小，最后一行会被裁掉。先按第一列的真实高度占好地方
        column(0).hidden().padding(.horizontal, inset).frame(maxWidth: .infinity).overlay {
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: 16) {
                    ForEach(Array(stride(from: 0, to: count, by: 4)), id: \.self) { start in
                        column(start).containerRelativeFrame(.horizontal) { [inset] width, _ in Self.columnWidth(in: width, inset: inset) }
                    }
                }
                .scrollTargetLayout()
            }
            .scrollTargetBehavior(.viewAligned)
            .contentMargins(.horizontal, inset, for: .scrollContent)
            .scrollIndicators(.hidden)
        }
    }

    private func column(_ start: Int) -> some View {
        VStack(spacing: 12) {
            ForEach(start..<min(start + 4, count), id: \.self) { index in
                SongRow(song: songs[index], number: isNumbered ? index + 1 : nil) { if let press { press(index) } else { app.player.play(songs, at: index) } }
            }
        }
    }
}

struct ShelfPlaceholder: View {
    let showsCards: Bool

    var body: some View {
        Group {
            if showsCards {
                HStack(spacing: 14) {
                    ForEach(0..<3, id: \.self) { _ in
                        VStack(alignment: .leading, spacing: 9) {
                            RoundedRectangle(cornerRadius: 12).fill(.fill.tertiary).frame(width: 148, height: 148)
                            Capsule().fill(.fill.quaternary).frame(width: 110, height: 10)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .modifier(Breathing())
            } else {
                VStack(spacing: 12) { SkeletonRows(count: 4) }
            }
        }
        .padding(.horizontal, 20)
        .clipped()
        .accessibilityHidden(true)
    }
}
