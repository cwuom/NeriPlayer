import NeriCore
import SwiftUI

/// 最近打开过的歌单、专辑和歌手，本地的和平台的排在一起，每个是一张带封套的唱片
struct RecordShelf: View {
    let items: [RecentCollection]
    /// 打开过的还很少时补上它，免得空着半排
    let favorites: LocalPlaylist?
    /// 宽屏上四张排得下一行，不用拉得很长叠成两行
    var isWide = false
    @Environment(AppModel.self) private var app
    /// 字调大时一排少放几张
    @ScaledMetric(relativeTo: .footnote) private var least: CGFloat = 150

    private struct Record: Identifiable {
        let id: String
        var ref: CollectionRef?
        var list: LocalPlaylist?
        var opened: RecentCollection?
    }

    private var records: [Record] {
        var found = items.map { item in
            Record(id: item.ref?.key ?? "\(item.playlistId)", ref: item.ref, list: item.ref == nil ? app.playlists.first { $0.id == item.playlistId } : nil, opened: item)
        }
        if found.count < 4, let favorites, favorites.songCount > 0, !found.contains(where: { $0.list?.id == favorites.id }) {
            found.append(Record(id: "\(favorites.id)", list: favorites))
        }
        return found
    }

    var body: some View {
        let records = records, rows = records.count > (isWide ? 4 : 2) ? 2 : 1, columns = (records.count + rows - 1) / rows
        VStack(alignment: .leading, spacing: 12) {
            SectionTitle("继续播放")
            ColumnPager(count: columns, least: least) { column in
                VStack(spacing: 10) {
                    ForEach(records[(column * rows)..<min(records.count, (column + 1) * rows)]) { card($0) }
                }
                .frame(maxHeight: .infinity, alignment: .top)
            }
        }
    }

    private func card(_ record: Record) -> some View {
        let list = record.list, ref = record.ref, item = record.opened
        let covers = list?.covers ?? [item?.coverUrl].compactMap { $0 }, symbol = list?.symbol ?? ref?.symbol ?? "music.note.list"
        let name = Text(verbatim: list?.displayName ?? item?.title ?? ""), isArtist = ref?.kind == .artist
        let count = Int(list?.songCount ?? item?.trackCount ?? 0)
        let detail = isArtist ? Text("歌手主页") : count > 0 ? Text("\(count) 首") : Text(ref?.platform.displayName ?? "本地歌单")
        let isCurrent = ref.map { $0.key == app.player.queueSource?.key } ?? (list != nil && app.player.queuePlaylist == list?.id)
        return NavigationLink(value: route(record)) {
            RecordCard(cover: covers.first, symbol: symbol, isRound: isArtist, title: name, detail: detail, isSpinning: isCurrent && app.player.isAdvancing)
        }
        .buttonStyle(RecordStyle())
        .heldMenu(covers: covers, symbol: symbol, isRound: isArtist, title: name, detail: detail) {
            if let list, list.songCount > 0 {
                Button("播放", systemImage: "play") { play(list, isShuffled: false) }
                Button("随机播放", systemImage: "shuffle") { play(list, isShuffled: true) }
            }
            if let ref { CollectionMenu(collection: ref) }
            // 打开过的还很少时会拿它补上，移走了也还在，就不给这一项
            if let item, items.count > 4 || list == nil || list?.id != favorites?.id { Button("从这里移除", systemImage: "minus.circle") { app.perform { try await app.core.forgetRecent(item: item) } } }
        }
    }

    private func play(_ list: LocalPlaylist, isShuffled: Bool) {
        app.perform {
            let songs = try await app.core.playlistSongs(id: list.id)
            if isShuffled { app.player.shuffle(songs, playlist: list.id) } else { app.player.play(songs, playlist: list.id) }
        }
    }

    private func route(_ record: Record) -> Route {
        if let ref = record.ref { return .collection(ref) }
        if record.list?.isLocalFiles == true { return .localSongs }
        return .playlist(id: record.list?.id ?? record.opened?.playlistId ?? 0, name: record.list?.displayName ?? record.opened?.title ?? "")
    }
}

/// 封套斜着放，唱片从右边露出一截；底色从封面里来
private struct RecordCard: View {
    let cover: String?
    let symbol: String
    let isRound: Bool
    let title: Text
    let detail: Text
    let isSpinning: Bool
    @State private var tone = Fetched<CoverTone>()
    @Environment(\.isHeldDown) private var isHeldDown

    var body: some View {
        let tint = tone.tone(of: cover)?.palette.accent ?? Palette.neutral.accent, shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        HStack(spacing: 7) {
            RecordSleeve(cover: cover, symbol: symbol, isRound: isRound, tint: tint, isSpinning: isSpinning, isOut: isHeldDown)
            VStack(alignment: .leading, spacing: 2) {
                title.font(.footnote.weight(.semibold)).foregroundStyle(.primary)
                detail.font(.caption).foregroundStyle(.secondary)
            }
            .lineLimit(1)
            .minimumScaleFactor(0.88)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.leading, 9)
        .padding(.trailing, 5)
        .padding(.vertical, 10)
        .background { CoverWash(tint: tint, shape: shape) }
        .contentShape(shape)
    }
}

/// 斜着的封套和后面的唱片。按住时封套扶正、唱片再滑出来一点
struct RecordSleeve: View {
    let cover: String?
    var symbol = "music.note"
    var isRound = false
    let tint: Color
    var isSpinning = false
    var isOut = false
    var size: CGFloat = 44

    var body: some View {
        ZStack(alignment: .leading) {
            VinylDisc(label: tint, isSpinning: isSpinning)
                .frame(width: size - 3, height: size - 3)
                .offset(x: size * 0.36 + (isOut ? 4 : 0))
            CoverImage(reference: cover, size: size, cornerRadius: isRound ? size / 2 : size * 0.13, symbol: symbol)
                .background(Color(.systemBackground), in: .rect(cornerRadius: isRound ? size / 2 : size * 0.13))
                .shadow(color: .black.opacity(0.22), radius: 2.5, x: 1, y: 1)
                .rotationEffect(.degrees(isRound || isOut ? 0 : -4))
        }
        .frame(width: size * 1.32, height: size, alignment: .leading)
        .accessibilityHidden(true)
    }
}

extension EnvironmentValues {
    /// 手指正按在这个按钮上
    @Entry fileprivate(set) var isHeldDown = false
}

/// 按下时把状态交给里面的唱片，整张卡片只微微缩小
private struct RecordStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        let isHeld = configuration.isPressed && !reduceMotion
        configuration.label
            .environment(\.isHeldDown, isHeld)
            .scaleEffect(isHeld ? 0.97 : 1)
            .opacity(configuration.isPressed && reduceMotion ? 0.65 : 1)
            .animation(isHeld ? .easeOut(duration: 0.14) : .spring(duration: 0.45, bounce: 0.35), value: configuration.isPressed)
    }
}
