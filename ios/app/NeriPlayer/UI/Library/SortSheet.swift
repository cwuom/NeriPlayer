import NeriCore
import SwiftUI
import UniformTypeIdentifiers

extension LocalPlaylistSortField {
    var displayName: LocalizedStringResource {
        switch self {
        case .title: "歌名"
        case .artist: "歌手名"
        case .album: "专辑名"
        case .trackNumber: "专辑曲序"
        case .fileName: "文件名"
        case .duration: "时长"
        case .dateAdded: "添加时间"
        case .playCount: "播放次数"
        case .listenTime: "收听时长"
        case .lastPlayed: "最近播放"
        default: "自定义顺序"
        }
    }

    var symbol: String {
        switch self {
        case .title: "music.note"
        case .artist: "music.microphone"
        case .album: "square.stack"
        case .trackNumber: "list.number"
        case .fileName: "doc"
        case .duration: "timer"
        case .dateAdded: "calendar.badge.plus"
        case .playCount: "play.circle"
        case .listenTime: "headphones"
        case .lastPlayed: "clock"
        default: "hand.draw"
        }
    }

    func direction(descending: Bool) -> LocalizedStringResource {
        switch self {
        case .title, .artist, .album, .trackNumber, .fileName: descending ? "Z → A" : "A → Z"
        case .duration, .listenTime: descending ? "长的在前" : "短的在前"
        case .dateAdded: descending ? "最新在前" : "最早在前"
        case .playCount: descending ? "最多在前" : "最少在前"
        case .lastPlayed: descending ? "最近听过在前" : "最久没听在前"
        default: descending ? "倒序" : "正序"
        }
    }
}

extension LocalPlaylistSortOrder {
    var isDefault: Bool { field == .custom && !descending }
}

/// 本地歌单的排序方式。选了就生效并记住，歌单里存的顺序不变，要固定下来再点“永久应用排序”
struct SortSheet: View {
    let playlistId: Int64
    /// 本地文件按扫描到的先后排，没有自己的顺序可改
    var canOrganize = true
    @State var order: LocalPlaylistSortOrder
    @State private var isPickingFile = false
    @State private var preview: OrderPreview?
    @State private var failure: LocalizedStringResource?
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section { row(.custom) } footer: {
                    if canOrganize, order.isDefault { Text("保存好的顺序，可在多选时拖动调整") }
                }
                Section("歌曲信息") {
                    ForEach(songFields, id: \.name) { row($0) }
                }
                Section("播放统计") { ForEach([LocalPlaylistSortField.playCount, .listenTime, .lastPlayed], id: \.name) { row($0) } }
                if canOrganize { organize }
            }
            .navigationTitle("排序方式")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
            .fileImporter(isPresented: $isPickingFile, allowedContentTypes: [.plainText, .commaSeparatedText, .tabSeparatedText]) { result in
                switch result {
                case .success(let url): Task { await read(url) }
                case .failure(let error): app.report(error)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .haptic(.selection, trigger: order)
    }

    /// 歌单里的歌不一定有文件，文件名只给本地文件用
    private var songFields: [LocalPlaylistSortField] {
        [.title, .artist, .album, .trackNumber] + (canOrganize ? [] : [.fileName]) + [.duration, .dateAdded]
    }

    private func row(_ field: LocalPlaylistSortField) -> some View {
        let isSelected = order.field == field
        return Button {
            // 再点一次选中的就换方向
            let descending = isSelected ? !order.descending : field.defaultDescending
            withAnimation(Motion.snappy) { order = LocalPlaylistSortOrder(field: field, descending: descending) }
            app.perform { try await app.core.organizer.setOrder(playlistId: playlistId, field: field, descending: descending) }
        } label: {
            HStack(spacing: 14) {
                Image(systemName: field.symbol).frame(width: 24).foregroundStyle(isSelected ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                Text(field.displayName).fontWeight(isSelected ? .semibold : .regular)
                Spacer()
                if isSelected {
                    Text(field.direction(descending: order.descending)).font(.subheadline).contentTransition(.opacity)
                    Image(systemName: "arrow.up").font(.footnote.weight(.bold)).rotationEffect(.degrees(order.descending ? 180 : 0))
                }
            }
            .foregroundStyle(isSelected ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary))
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    private var organize: some View {
        Section {
            Button {
                app.perform {
                    try await app.core.organizer.keepOrder(playlistId: playlistId)
                    withAnimation(Motion.snappy) { order = LocalPlaylistSortOrder(field: .custom, descending: false) }
                    app.show("已永久应用排序")
                }
            } label: { Label { VStack(alignment: .leading, spacing: 2) { Text("永久应用排序"); Text("保存为自定义顺序").font(.footnote).foregroundStyle(.secondary) } } icon: { Image(systemName: "pin") } }
                .disabled(order.isDefault)
            Button { isPickingFile = true } label: { Label("从 txt / csv 导入顺序", systemImage: "doc.text") }
            if let preview {
                VStack(alignment: .leading, spacing: 8) {
                    Text("匹配 \(preview.matched) 首，未匹配 \(preview.unmatched.count) 首").font(.subheadline.weight(.medium))
                    if !preview.unmatched.isEmpty {
                        Text("未匹配：\(preview.unmatched.prefix(5).joined(separator: "、"))").font(.footnote).foregroundStyle(.secondary).lineLimit(3)
                    }
                    Button("应用导入的顺序") {
                        app.perform {
                            try await app.core.organizer.applyOrder(playlistId: playlistId, preview: preview)
                            app.show("已永久应用排序")
                            dismiss()
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.capsule)
                    .controlSize(.small)
                }
                .padding(.vertical, 4)
            }
            if let failure { Text(failure).font(.footnote).foregroundStyle(.red) }
        } header: { Text("整理顺序") } footer: { Text("按文件里的歌名重排，未提到的歌留在末尾。改动都记在操作记录里，随时可以撤销。") }
    }

    private func read(_ url: URL) async {
        preview = nil
        failure = nil
        let isScoped = url.startAccessingSecurityScopedResource()
        defer { if isScoped { url.stopAccessingSecurityScopedResource() } }
        let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
        guard size <= 2 << 20 else { return failure = "文件超过 2 MB，请换一个更小的 txt / csv" }
        guard let data = try? Data(contentsOf: url), let text = LocalScanner.decodeText(data) else {
            return failure = "无法读取这个文件，请确认是 utf-8 或 gbk 编码的 txt / csv"
        }
        do {
            let result = try await app.core.organizer.previewOrder(playlistId: playlistId, text: text)
            if result.isTooLong {
                failure = "文件的行数太多，请换一个更小的 txt / csv"
            } else if result.matched == 0 {
                failure = "文件里没有匹配到歌单中的歌曲"
            } else {
                withAnimation(Motion.gentle) { preview = result }
            }
        } catch { failure = error.kind.text }
    }
}

/// 把选中的歌整体挪到某个位置，下面直接看得到挪完的样子
struct MoveSheet: View {
    let songs: [Song]
    let picked: Set<String>
    let apply: (Int) -> Void
    @State private var position = 1
    @FocusState private var isFocused: Bool
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let moving = songs.filter { picked.contains($0.key) }, rest = songs.filter { !picked.contains($0.key) }
        let last = rest.count + 1
        let at = min(max(position, 1), last) - 1
        NavigationStack {
            Form {
                Section {
                    LabeledContent("最终起始序号") {
                        TextField("1", value: $position, format: .number.grouping(.never))
                            .keyboardType(.numberPad)
                            .multilineTextAlignment(.trailing)
                            .focused($isFocused)
                            .font(.body.monospacedDigit())
                    }
                    if last > 1 {
                        Slider(value: .init(get: { Double(at + 1) }, set: { position = Int($0.rounded()) }), in: 1...Double(last))
                    }
                    HStack {
                        Button("列表开头") { withAnimation(Motion.snappy) { position = 1 } }
                        Spacer()
                        Button("列表末尾") { withAnimation(Motion.snappy) { position = last } }
                    }
                    .buttonStyle(.borderless)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                } footer: { Text("序号以移动后的列表为准，可选范围 1–\(last)") }
                Section("移动后的顺序") {
                    ForEach(Array(rest[max(0, at - 2)..<at].enumerated()), id: \.element.key) { line(max(0, at - 2) + $0.offset + 1, $0.element) }
                    ForEach(Array(moving.prefix(5).enumerated()), id: \.element.key) { line(at + $0.offset + 1, $0.element, isMoving: true) }
                    if moving.count > 5 { Text("还有 \(moving.count - 5) 首").font(.footnote).foregroundStyle(.secondary) }
                    ForEach(Array(rest[at..<min(rest.count, at + 3)].enumerated()), id: \.element.key) { line(at + moving.count + $0.offset + 1, $0.element) }
                }
            }
            .animation(Motion.snappy, value: at)
            .navigationTitle("插入到指定位置")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("确认插入") {
                        apply(at + 1)
                        dismiss()
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func line(_ number: Int, _ song: Song, isMoving: Bool = false) -> some View {
        HStack(spacing: 12) {
            Text(number, format: .number.grouping(.never)).font(.footnote.monospacedDigit()).foregroundStyle(.secondary).frame(minWidth: 28, alignment: .trailing)
            Text(song.title).fontWeight(isMoving ? .semibold : .regular).foregroundStyle(isMoving ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary)).lineLimit(1)
            Spacer(minLength: 0)
            Text(song.artist).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
        }
    }
}
