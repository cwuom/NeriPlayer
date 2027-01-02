import NeriCore
import SwiftUI

/// 队列里正在多选。放在播放页上，横竖屏切换时换了一种排法，选好的也还在
@Observable
final class QueuePicking {
    var isOn = false
    var keys: Set<String> = []

    func stop() { if isOn { (isOn, keys) = (false, []) } }
}

/// 播放页里的队列：按住拖动排序，左滑移除，点一下跳过去；多选后可以成批处理
struct QueueView: View {
    let horizontalPadding: CGFloat
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @Environment(QueuePicking.self) private var picking
    /// 刚跳过去的那首，列表要跟过去
    @State private var jumped: String?
    @State private var asksToClear = false
    @State private var isAskingNumber = false
    @State private var wantedNumber = ""

    private var isSelecting: Bool {
        get { picking.isOn }
        nonmutating set { picking.isOn = newValue }
    }

    private var selection: Set<String> {
        get { picking.keys }
        nonmutating set { picking.keys = newValue }
    }

    var body: some View {
        let player = app.player
        ScrollViewReader { scroller in
            VStack(spacing: 6) {
                Group {
                    if isSelecting { selectionBar } else { header { locate(scroller, animated: true) } }
                }
                // 这一条是工具栏，字再大就把下面的歌挤没了
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .frame(minHeight: 34)
                .padding(.horizontal, horizontalPadding)
                .padding(.top, 12)
                List {
                    ForEach(player.queueRows) { item in row(item.song, index: item.index, isCurrent: item.index == player.queueIndex) }
                    .onMove(perform: isSelecting ? nil : { source, destination in
                        guard let from = source.first else { return }
                        app.core.player.moveItem(from: Int32(from), to: Int32(destination > from ? destination - 1 : destination))
                    })
                    .onDelete(perform: isSelecting ? nil : { offsets in
                        app.core.player.removeItems(keys: offsets.map { player.queue[$0].key })
                    })
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
                .scrollIndicators(.hidden)
                .environment(\.defaultMinListRowHeight, 58)
                .mask { EdgeFade() }
                .onAppear { locate(scroller, animated: false) }
                .onChange(of: jumped) { _, key in
                    guard let key else { return }
                    jumped = nil
                    withAnimation(Motion.gentle) { scroller.scrollTo(key, anchor: Self.place) }
                }
            }
        }
        .animation(Motion.snappy, value: isSelecting)
        .onChange(of: player.queue.isEmpty) { isSelecting = false }
        .alert("清空播放列表？", isPresented: $asksToClear) {
            Button("全部清空", role: .destructive) { app.core.player.clear() }
            Button("取消", role: .cancel) {}
        } message: { Text(app.isListeningTogether ? "一起听的时候会留下正在放的这一首。歌单里的歌不受影响。" : "正在放的也会停下。歌单里的歌不受影响。") }
        .alert("跳到第几首", isPresented: $isAskingNumber) {
            TextField("1–\(player.queue.count)", text: $wantedNumber).keyboardType(.numberPad)
            Button("跳过去", action: jumpToNumber)
            Button("取消", role: .cancel) {}
        }
    }

    private func locate(_ scroller: ScrollViewProxy, animated: Bool) {
        // 正在选歌时回到选中的第一首，不跳到正在放的那首
        let picked = isSelecting ? app.player.queue.first { selection.contains($0.key) }?.key : nil
        guard let key = picked ?? app.player.song?.key else { return }
        withAnimation(animated ? Motion.gentle : nil) { scroller.scrollTo(key, anchor: Self.place) }
    }

    private static let place = UnitPoint(x: 0, y: 0.15)

    private func header(locate: @escaping () -> Void) -> some View {
        HStack(spacing: 0) {
            Text(app.player.isHeartbeat ? "心动模式" : "播放列表").font(.headline)
                + Text(verbatim: "  \(app.player.queue.count)").font(.subheadline.monospacedDigit()).foregroundStyle(.white.opacity(0.5))
            Spacer(minLength: 0)
            Button("回到正在播放", systemImage: "scope", action: locate)
            Button("选择", systemImage: "checkmark.circle") {
                selection = []
                isSelecting = true
            }
            // 图标里有个勾，系统会误报成“已选中”
            .accessibilityRemoveTraits(.isSelected)
            Menu {
                if let origin { Button("打开“\(origin.title)”", systemImage: "music.note.list") { router.open(origin.route) } }
                Button("跳到第几首…", systemImage: "number") {
                    wantedNumber = ""
                    isAskingNumber = true
                }
                Button("存为歌单", systemImage: "text.badge.plus") { router.addingToPlaylist = AddRequest(songs: app.player.queue) }
                Button("清空后面的歌", systemImage: "text.badge.minus", action: clearUpcoming)
                Button("全部清空", systemImage: "trash", role: .destructive) { asksToClear = true }
            } label: { Label("更多操作", systemImage: "ellipsis") }
        }
        .labelStyle(QueueIconStyle())
        .buttonStyle(.pressable)
    }

    /// 队列是从哪一页放起来的；歌单后来被删掉就不显示
    private var origin: (title: String, route: Route)? {
        let player = app.player
        if let playlist = app.playlists.first(where: { $0.id == player.queuePlaylist }) {
            return (playlist.displayName, playlist.isLocalFiles ? .localSongs : .playlist(id: playlist.id, name: playlist.displayName))
        }
        return player.queueSource.map { ($0.title, .collection($0)) }
    }

    private func clearUpcoming() {
        let before = app.core.player.current.queue, gone = app.player.queue.dropFirst(app.player.queueIndex + 1)
        guard !gone.isEmpty else { return app.show("后面没有歌了", symbol: "info.circle") }
        let canUndo = app.core.player.canPutBack(before: before)
        app.core.player.clearUpcoming()
        app.show("已清空后面的 \(gone.count) 首", action: canUndo ? .init(title: "撤销") { app.core.player.putBack(before: before) } : nil)
    }

    private func jumpToNumber() {
        guard let number = Int(wantedNumber.trimmed), app.player.queue.indices.contains(number - 1) else {
            return app.show("没有这一首，一共 \(app.player.queue.count) 首")
        }
        jumped = app.player.queue[number - 1].key
        app.core.player.jumpTo(index: Int32(number - 1))
    }

    private var selectionBar: some View {
        let queue = app.player.queue
        let picked = app.player.queueRows.filter { selection.contains($0.id) }.map(\.song)
        let choices = Group {
            Button(picked.count == queue.count ? "全不选" : "全选") { selection = picked.count == queue.count ? [] : Set(queue.map(\.key)) }
                .font(.subheadline.weight(.medium))
            Button("反选") { selection = Set(queue.map(\.key)).subtracting(selection) }.font(.subheadline.weight(.medium))
            Text(picked.count, format: .number).font(.subheadline.monospacedDigit()).foregroundStyle(.white.opacity(0.5))
        }
        let deeds = Group {
            Group {
                Button("接下来播放", systemImage: "text.line.first.and.arrowtriangle.forward") {
                    app.core.player.playNextFromQueue(keys: picked.map(\.key))
                    isSelecting = false
                }
                Button("添加到歌单", systemImage: "text.badge.plus") {
                    router.addingToPlaylist = AddRequest(songs: picked) { if picked.include(selection) { isSelecting = false } }
                }
                Button("移除", systemImage: "trash") {
                    app.core.player.removeItems(keys: picked.map(\.key))
                    isSelecting = false
                }
            }
            .labelStyle(QueueIconStyle())
            .disabled(picked.isEmpty)
            .opacity(picked.isEmpty ? 0.4 : 1)
            Button("完成") { isSelecting = false }.font(.subheadline.weight(.semibold))
        }
        let fixedChoices = choices.lineLimit(1).fixedSize(), fixedDeeds = deeds.lineLimit(1).fixedSize()
        func line(_ gap: CGFloat) -> some View {
            HStack(spacing: gap) {
                fixedChoices
                Spacer(minLength: 0)
                fixedDeeds
            }
        }
        // 窄屏先收紧间距，字很大时再分成两行；有的语言字特别长，两行也放不下，就放得下几个放几个
        return ViewThatFits(in: .horizontal) {
            line(16)
            line(7)
            VStack(spacing: 2) {
                HStack(spacing: 16) {
                    fixedChoices
                    Spacer(minLength: 0)
                }
                HStack(spacing: 7) {
                    Spacer(minLength: 0)
                    fixedDeeds
                }
            }
            VStack(alignment: .leading, spacing: 8) {
                FlowLayout(spacing: 16) { choices }
                FlowLayout(spacing: 7) { deeds }
            }
        }
        .buttonStyle(.pressable)
    }

    private func row(_ song: Song, index: Int, isCurrent: Bool) -> some View {
        let isPicked = selection.contains(song.key)
        return Button {
            if !isSelecting { app.core.player.jumpTo(index: Int32(index)) } else if isPicked { selection.remove(song.key) } else { selection.insert(song.key) }
        } label: {
            HStack(spacing: 12) {
                if isSelecting {
                    Image(systemName: isPicked ? "checkmark.circle.fill" : "circle").font(.title3).foregroundStyle(.white.opacity(isPicked ? 1 : 0.4))
                        .contentTransition(.symbolEffect(.replace))
                        .transition(.move(edge: .leading).combined(with: .opacity))
                }
                CoverImage(reference: song.coverUrl, size: 42, cornerRadius: 6, symbol: song.symbol)
                    .overlay {
                        if isCurrent {
                            RoundedRectangle(cornerRadius: 6, style: .continuous).fill(.black.opacity(0.45))
                            PlayingBars(isActive: app.player.isAdvancing, isInPlayer: true)
                        }
                    }
                VStack(alignment: .leading, spacing: 2) {
                    Text(song.title).font(.body.weight(isCurrent ? .semibold : .regular))
                    if !song.artist.isEmpty { Text(song.artist).font(.footnote).foregroundStyle(.white.opacity(0.55)) }
                }
                .lineLimit(1)
                Spacer(minLength: 0)
                if app.player.recommended.contains(song.key) {
                    Image(systemName: "bolt.heart").font(.footnote).foregroundStyle(.white.opacity(0.45)).accessibilityLabel("心动模式推荐")
                }
                if !isSelecting { Image(systemName: "line.3.horizontal").font(.footnote).foregroundStyle(.white.opacity(0.3)).accessibilityHidden(true) }
            }
            .contentShape(.rect)
            .opacity(index < app.player.queueIndex && !isSelecting ? 0.5 : 1)
        }
        .buttonStyle(.plain)
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .listRowInsets(.init(top: 5, leading: horizontalPadding, bottom: 5, trailing: horizontalPadding))
        .accessibilityAddTraits(isSelecting ? (isPicked ? .isSelected : []) : (isCurrent ? .isSelected : []))
    }
}

private struct QueueIconStyle: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        // 用系统的“只显示图标”，旁白才读得到按钮名
        Label(configuration).labelStyle(.iconOnly).font(.system(size: 16, weight: .medium)).foregroundStyle(.white.opacity(0.75)).frame(width: 44, height: 44).contentShape(.rect)
    }
}
