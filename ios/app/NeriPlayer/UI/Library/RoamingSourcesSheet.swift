import NeriCore
import SwiftUI

/// 勾选歌单，每个写着分析过几首。用来选漫游范围，或者挑几个拿去预处理
struct RoamingSourcesSheet: View {
    enum Purpose: Identifiable {
        case scope, prepare
        var id: Self { self }
    }

    let purpose: Purpose
    let confirm: (Set<String>) -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    /// 没动过时照卡片上选着的
    @State private var chosen: Set<String>?

    var body: some View {
        // 删掉了的歌单不算选中，不然一个都没勾也能确定
        let list = sources, selected = (chosen ?? app.localRoaming.state.pick.sources).intersection(list.map(\.key))
        NavigationStack {
            List {
                if purpose == .scope {
                    row(Text("全部歌曲"), nil, isOn: selected.isEmpty) { chosen = [] } cover: {
                        CoverImage(reference: nil, size: 48, cornerRadius: 9, symbol: "square.stack")
                    }
                }
                ForEach(list, id: \.key) { source in
                    row(Text(verbatim: name(source)), Text("已分析 \(Int(source.analyzed))/\(Int(source.total)) 首"), isOn: selected.contains(source.key)) {
                        chosen = selected.symmetricDifference([source.key])
                    } cover: {
                        CoverImage(reference: source.coverUrl, size: 48, cornerRadius: 9, symbol: "music.note.list")
                    }
                }
            }
            .listStyle(.plain)
            .navigationTitle(purpose == .scope ? "漫游范围" : "选歌单预处理")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(purpose == .scope ? "完成" : "继续") {
                        confirm(selected)
                        dismiss()
                    }
                    .disabled(purpose == .prepare && selected.isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .haptic(.selection, trigger: selected)
    }

    private var sources: [RoamingSource] { app.localRoaming.sources.filter { purpose == .scope || !$0.remaining.isEmpty } }

    /// 两张系统歌单在数据里用固定的中文名
    private func name(_ source: RoamingSource) -> String { app.playlists.first { $0.id == source.playlistId }?.displayName ?? source.name }

    private func row(_ title: Text, _ detail: Text?, isOn: Bool, toggle: @escaping () -> Void, @ViewBuilder cover: () -> some View) -> some View {
        Button(action: toggle) {
            HStack(spacing: 14) {
                cover()
                VStack(alignment: .leading, spacing: 3) {
                    title
                    detail?.font(.subheadline).foregroundStyle(.secondary).monospacedDigit()
                }
                .lineLimit(1)
                Spacer(minLength: 0)
                Image(systemName: isOn ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
                    .contentTransition(.symbolEffect(.replace))
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .animation(Motion.snappy, value: isOn)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

/// 一个自动歌单：可以只在里面漫游，也可以存成本地歌单。打开期间不跟着新分析的歌变，免得点歌时列表在动
struct RoamingAlbumPage: View {
    let pick: RoamingPick
    @Environment(AppModel.self) private var app
    @State private var songs = Loadable<[Song]>.loading
    @State private var attempt = 0

    var body: some View {
        let model = app.localRoaming, name = pick.label(model.feelings), list = songs.value ?? [], isRoaming = model.state.running == pick
        TrackListPage(
            header: .init(title: name, subtitle: String(localized: "自动歌单"), covers: distinctCovers(list), symbol: "waveform"), content: songs, retry: { attempt += 1 }
        ) {
            if !list.isEmpty { Button("存为本地歌单", systemImage: "square.and.arrow.down.on.square") { app.saveAsPlaylist(list, name: name) } }
        } extra: {
            if !list.isEmpty {
                HStack(spacing: 10) {
                    ShelfButton(isRoaming ? "结束漫游" : "开始漫游", symbol: isRoaming ? "stop.fill" : "waveform") { if isRoaming { model.stop() } else { model.start(pick) } }
                    ShelfButton("存为本地歌单", symbol: "square.and.arrow.down.on.square") { app.saveAsPlaylist(list, name: name) }
                }
                .listRowSeparator(.hidden)
                .listRowInsets(.init(top: 0, leading: 20, bottom: 12, trailing: 20))
            }
        }
        .task(id: attempt) {
            do {
                let found = try await app.core.localRoaming.albumSongs(album: pick)
                withAnimation(Motion.gentle) { songs = .ready(found) }
            } catch { if !error.isCancellation { songs = .failed(error.kind) } }
        }
    }
}
