import NeriCore
import SwiftUI

/// 歌单操作记录：看改过什么，撤销、重做，或者回退到某一步之前。`playlistId` 为 0 时是全部歌单
struct PlaylistHistorySheet: View {
    var playlistId: Int64 = 0

    private enum Source: CaseIterable { case all, local, sync }
    private enum Category: CaseIterable {
        case playlist, songs, order, imports, undo

        var title: LocalizedStringKey {
            switch self {
            case .playlist: "歌单"
            case .songs: "歌曲"
            case .order: "排序"
            case .imports: "导入"
            case .undo: "撤销与回退"
            }
        }

        init(_ action: PlaylistAction) {
            self = switch action {
            case .addSongs, .removeSongs: .songs
            case .reorder, .insert, .applySort: .order
            case .import: .imports
            case .undo, .rollback: .undo
            default: .playlist
            }
        }
    }

    private enum Question {
        case clear, rollBack(PlaylistChange)
        /// 撤销会删掉的歌单里还有歌
        case delete(PlaylistChange, target: Int64, redo: Bool, doomed: [LocalPlaylist])
    }

    @State private var changes: [PlaylistChange]?
    @State private var failure: ErrorKind?
    @State private var source = Source.all
    @State private var category: Category?
    @State private var expanded: Int64?
    @State private var busy: Int64?
    @State private var question: Question?
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let inSource = (changes ?? []).filter { source == .all || $0.fromSync == (source == .sync) }
        let counts = Dictionary(grouping: inSource) { Category($0.action) }.mapValues(\.count)
        let category = category.flatMap { counts[$0] == nil ? nil : $0 }
        let shown = inSource.filter { category == nil || Category($0.action) == category }
        NavigationStack {
            List {
                if let changes, !changes.isEmpty {
                    filters(counts: counts, total: inSource.count, selected: category).listRowSeparator(.hidden).listRowInsets(.init(top: 4, leading: 0, bottom: 8, trailing: 0))
                }
                if let failure, changes == nil {
                    FailureView(kind: failure) { Task { await load() } }.listRowSeparator(.hidden)
                } else if changes == nil {
                    SkeletonRows(count: 5)
                } else if changes?.isEmpty == true {
                    ContentUnavailableView {
                        Label("还没有操作记录", systemImage: "clock.arrow.circlepath")
                    } description: { Text("本机操作和云同步带来的新建、删除、加歌、删歌、排序与导入都会出现在这里，保留 30 天，随时可以撤销。") }
                        .listRowSeparator(.hidden)
                } else if shown.isEmpty {
                    Text("没有符合条件的记录").foregroundStyle(.secondary).frame(maxWidth: .infinity).padding(.vertical, 40).listRowSeparator(.hidden)
                }
                ForEach(days(shown), id: \.date) { day in
                    Section { ForEach(day.changes, id: \.id) { row($0) } } header: { Text(title(of: day.date)) }
                }
            }
            .listStyle(.plain)
            .animation(Motion.gentle, value: shown.map(\.id))
            .navigationTitle("操作记录")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("清空记录", systemImage: "trash") { question = .clear }.disabled(changes?.isEmpty ?? true) }
                ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } }
            }
            .alert(questionTitle, isPresented: .init(get: { question != nil }, set: { if !$0 { question = nil } }), presenting: question) { question in
                Button("取消", role: .cancel) {}
                Button("确定", role: .destructive) { answer(question) }
            } message: { questionText($0) }
        }
        .presentationDetents([.large])
        .task(id: app.libraryRevision) { await load() }
    }

    private func load() async {
        do {
            changes = try await app.core.history.list(playlistId: playlistId)
            failure = nil
        } catch { failure = error.kind }
    }

    // MARK: 筛选

    private func filters(counts: [Category: Int], total: Int, selected: Category?) -> some View {
        VStack(spacing: 10) {
            Picker("来源", selection: $source) {
                Text("全部").tag(Source.all)
                Text("本机操作").tag(Source.local)
                Text("云同步").tag(Source.sync)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 16)
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    chip("全部", total, isOn: selected == nil) { category = nil }
                    ForEach(Category.allCases, id: \.self) { item in
                        if let count = counts[item] { chip(item.title, count, isOn: selected == item) { category = item } }
                    }
                }
            }
            .contentMargins(.horizontal, 16, for: .scrollContent)
            .scrollIndicators(.hidden)
        }
    }

    private func chip(_ title: LocalizedStringKey, _ count: Int, isOn: Bool, action: @escaping () -> Void) -> some View {
        Button { withAnimation(Motion.snappy) { action() } } label: {
            HStack(spacing: 5) {
                Text(title)
                Text(count, format: .number).monospacedDigit().opacity(0.7)
            }
            .font(.footnote.weight(.medium))
            .foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(Color.primary))
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .background(isOn ? AnyShapeStyle(.tint.opacity(0.15)) : AnyShapeStyle(Color(.tertiarySystemFill)), in: .capsule)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }

    private func days(_ changes: [PlaylistChange]) -> [(date: Date, changes: [PlaylistChange])] {
        let calendar = Calendar.current
        let grouped = Dictionary(grouping: changes) { calendar.startOfDay(for: $0.date) }
        return grouped.keys.sorted(by: >).map { ($0, grouped[$0] ?? []) }
    }

    private func title(of day: Date) -> String {
        let calendar = Calendar.current
        if calendar.isDateInToday(day) { return String(localized: "今天") }
        if calendar.isDateInYesterday(day) { return String(localized: "昨天") }
        return day.formatted(.dateTime.month().day().weekday())
    }

    // MARK: 一条记录

    @ViewBuilder
    private func row(_ change: PlaylistChange) -> some View {
        let isOpen = expanded == change.id
        VStack(alignment: .leading, spacing: 10) {
            Button { withAnimation(Motion.gentle) { expanded = isOpen ? nil : change.id } } label: {
                HStack(alignment: .top, spacing: 12) {
                    Image(systemName: change.symbol)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.tint)
                        .frame(width: 34, height: 34)
                        .background(.tint.opacity(0.12), in: .circle)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(change.title).font(.body.weight(.medium)).strikethrough(change.isReverted, color: .secondary)
                        if let detail { Text(detail(change)).font(.footnote).foregroundStyle(.secondary).lineLimit(2) }
                        HStack(spacing: 6) {
                            Text(change.date, format: .dateTime.hour().minute())
                            if change.fromSync { Label("云同步", systemImage: "icloud").labelStyle(.titleOnly) }
                            if change.isReverted { Text("已撤销") }
                        }
                        .font(.caption)
                        .foregroundStyle(.tertiary)
                    }
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.down").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).rotationEffect(.degrees(isOpen ? 180 : 0)).padding(.top, 9)
                }
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            if isOpen {
                ChangeSongs(change: change, playlistId: playlistId).padding(.leading, 46)
                actions(change).padding(.leading, 46)
            }
        }
        .opacity(change.isReverted ? 0.65 : 1)
        .padding(.vertical, 4)
        .alignmentGuide(.listRowSeparatorLeading) { _ in 46 }
    }

    private var detail: ((PlaylistChange) -> String)? {
        { change in
            var parts: [String] = []
            if playlistId == 0, change.action != .create, change.action != .delete_, change.action != .rename, let first = change.playlistName {
                parts.append(change.playlistNames.count > 1 ? String(localized: "\(first) 等 \(change.playlistNames.count) 个歌单") : first)
            }
            if !change.samples.isEmpty { parts.append(change.samples.joined(separator: "、")) }
            return parts.joined(separator: " · ")
        }
    }

    private func actions(_ change: PlaylistChange) -> some View {
        ButtonRow {
            if change.isReverted {
                if change.revertingId != 0 {
                    Button("重做", systemImage: "arrow.uturn.forward") { ask(change, target: change.revertingId, redo: true) }
                }
            } else {
                Button("撤销", systemImage: "arrow.uturn.backward") { ask(change, target: change.id, redo: false) }
            }
            if change.rollbackSteps > 1 { Button("回退到这一步之前", systemImage: "backward.end") { question = .rollBack(change) } }
            if busy == change.id { ProgressView().controlSize(.small) }
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.capsule)
        .controlSize(.small)
        .disabled(busy != nil)
    }

    // MARK: 撤销

    /// 撤销会把里面有歌的歌单整张删掉时，先问一句
    private func ask(_ change: PlaylistChange, target: Int64, redo: Bool) {
        Task {
            let doomed = (try? await app.core.history.deletedByUndo(id: target, playlistId: playlistId)) ?? []
            if doomed.count > 1 || doomed.contains(where: { $0.songCount > 0 }) {
                question = .delete(change, target: target, redo: redo, doomed: doomed)
            } else {
                run(change.id, redo: redo) { try await $0.undo(id: target, playlistId: playlistId) }
            }
        }
    }

    private func answer(_ question: Question) {
        switch question {
        case .clear: app.perform { try await app.core.history.clear(playlistId: playlistId); await load() }
        case .rollBack(let change): run(change.id) { try await $0.rollBack(id: change.id, playlistId: playlistId) }
        case .delete(let change, let target, let redo, _): run(change.id, redo: redo) { try await $0.undo(id: target, playlistId: playlistId) }
        }
    }

    private func run(_ id: Int64, redo: Bool = false, _ work: @escaping (PlaylistHistory) async throws -> RevertOutcome) {
        guard busy == nil else { return }
        busy = id
        let symbol = redo ? "arrow.uturn.forward" : "arrow.uturn.backward"
        Task {
            defer { busy = nil }
            do {
                switch try await work(app.core.history) {
                case .done: app.show(redo ? "已重做" : "已撤销", symbol: symbol)
                case .partial: app.show(redo ? "部分内容之后又被改动过，已重做能重做的部分" : "部分内容之后又被改动过，已撤销能撤销的部分", symbol: symbol)
                case .nothingToDo: app.show("当前已经是操作前的状态", symbol: "info.circle")
                default: app.show("这条记录已失效", symbol: "exclamationmark.triangle")
                }
                await load()
            } catch { app.report(error) }
        }
    }

    private var questionTitle: LocalizedStringKey {
        switch question {
        case .clear, nil: "清空操作记录？"
        case .rollBack: "回退歌单？"
        case .delete(_, _, let redo, _): redo ? "重做删除？" : "撤销新建？"
        }
    }

    private func questionText(_ question: Question) -> Text {
        switch question {
        case .clear:
            return playlistId == 0 ? Text("清空后无法再通过记录撤销这些操作，歌单本身不受影响。")
                : Text("只清空这个歌单相关的操作记录，其他歌单的记录和歌单本身都不受影响。")
        case .rollBack(let change): return Text("将从最新往回依次撤销 \(change.rollbackSteps) 步操作，回退后也可以整体撤销。")
        case .delete(_, _, let redo, let doomed):
            let name = doomed.first?.displayName ?? "", songs = doomed.reduce(0) { $0 + $1.songCount }
            if doomed.count > 1 {
                return redo ? Text("重做会删除「\(name)」等 \(doomed.count) 个歌单，里面的歌也会移走，之后可以再撤销恢复。")
                    : Text("撤销会删除「\(name)」等 \(doomed.count) 个歌单，里面的歌也会移走，之后可以再撤销恢复。")
            }
            return redo ? Text("歌单「\(name)」现在有 \(songs) 首歌，重做会删除这个歌单，之后也可以再撤销恢复。")
                : Text("歌单「\(name)」现在有 \(songs) 首歌，撤销会删除这个歌单，之后也可以再撤销恢复。")
        }
    }
}

extension PlaylistChange {
    /// 系统歌单在记录里也是固定的中文名
    var playlistName: String? {
        switch playlistIds.first?.int64Value {
        case LocalPlaylist.favoritesId: String(localized: "我喜欢的音乐")
        case LocalPlaylist.filesId: String(localized: "本地文件")
        default: playlistNames.first
        }
    }

    var date: Date { Date(timeIntervalSince1970: Double(time) / 1000) }

    var title: String {
        let name = playlistName ?? ""
        return switch action {
        case .create: String(localized: "新建歌单「\(name)」")
        case .delete_: String(localized: "删除歌单「\(name)」")
        case .rename: String(localized: "「\(renamedFrom)」改名为「\(renamedTo)」")
        case .addSongs: String(localized: "添加了 \(addedCount) 首")
        case .removeSongs: String(localized: "移除了 \(removedCount) 首")
        case .reorder: String(localized: "调整了 \(movedCount) 首的位置")
        case .insert: String(localized: "把 \(movedCount) 首插入到指定位置")
        case .applySort: String(localized: "永久应用排序")
        case .import: String(localized: "导入了 \(addedCount) 首")
        case .rollback: String(localized: "回退了 \(revertedCount) 步操作")
        case .undo:
            if let origin { isRedo ? String(localized: "重做：\(origin.title)") : String(localized: "撤销：\(origin.title)") } else { String(localized: "撤销了一步操作") }
        default: String(localized: "编辑歌单")
        }
    }

    var symbol: String {
        switch action {
        case .create: "plus"
        case .delete_: "trash"
        case .rename, .edit: "pencil"
        case .addSongs: "text.badge.plus"
        case .removeSongs: "text.badge.minus"
        case .reorder, .insert, .applySort: "arrow.up.arrow.down"
        case .import: "square.and.arrow.down"
        default: "arrow.uturn.backward"
        }
    }
}

/// 展开后才去取具体是哪些歌
private struct ChangeSongs: View {
    let change: PlaylistChange
    let playlistId: Int64
    @State private var songs: PlaylistChangeSongs?
    @Environment(AppModel.self) private var app

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let songs {
                part("加入的歌", songs.added)
                part("移除的歌", songs.removed)
                part("调整位置", songs.moved)
            }
        }
        .task {
            let found = try? await app.core.history.songs(id: change.id, playlistId: playlistId)
            withAnimation(Motion.gentle) { songs = found }
        }
    }

    @ViewBuilder
    private func part(_ title: LocalizedStringKey, _ names: [String]) -> some View {
        if !names.isEmpty {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                ForEach(Array(names.prefix(12).enumerated()), id: \.offset) { Text($0.element).font(.footnote).lineLimit(1) }
                if names.count > 12 { Text("还有 \(names.count - 12) 首").font(.footnote).foregroundStyle(.secondary) }
            }
        }
    }
}
