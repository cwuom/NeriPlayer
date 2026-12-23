import NeriCore
import SwiftUI

/// 给一整张列表的在线歌曲换上正式的歌名、歌手、封面和歌词，核对以后再存
struct CompletionSheet: View {
    let songs: [Song]
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    /// 点了“完成”。面板收起来以后才清掉这一批，不然会先闪一下选项页
    @State private var isDone = false

    var body: some View {
        let model = app.completion
        NavigationStack {
            Group {
                if let state = model.state {
                    if state.stage == .finished { CompletionResult(model: model, state: state, finish: finish) } else { CompletionList(model: model, state: state, finish: finish) }
                } else { CompletionSetup(model: model, songs: songs) }
            }
            .animation(Motion.gentle, value: model.state?.stage)
            .navigationTitle("补全歌曲信息")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } } }
        }
        .presentationDetents([.large])
        .onAppear { model.isShown = true }
        .onDisappear {
            model.isShown = false
            // 结果看过了，下次打开重新选；没核对完的留着
            if isDone || model.state?.stage == .finished { model.close() }
        }
    }

    private func finish() {
        isDone = true
        dismiss()
    }
}

// MARK: 选做什么

private struct CompletionSetup: View {
    @Bindable var model: CompletionModel
    let songs: [Song]
    @State private var sorted: CompletionSongs?
    @State private var showsMore = false

    var body: some View {
        Group {
            if let sorted {
                if sorted.total == 0 {
                    ContentUnavailableView("当前列表没有可以补全的在线歌曲", systemImage: "wand.and.sparkles")
                } else { form(sorted) }
            } else { Color.clear }
        }
        // 歌单可能还在一页一页载入
        .task(id: songs.count) {
            if sorted == nil { await model.loadOptions() }
            let next = model.sort(songs)
            model.fit(next)
            sorted = next
        }
    }

    private func form(_ songs: CompletionSongs) -> some View {
        Form {
            if songs.videos > 0, songs.videos < songs.total {
                Section {
                    Picker("处理哪些歌", selection: $model.options.scope) {
                        Text("哔哩哔哩 \(songs.videos)").tag(SyncSongCompletionScope.bilibili)
                        Text("全部在线歌曲 \(songs.total)").tag(SyncSongCompletionScope.allOnline)
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                } header: { Text("处理哪些歌") } footer: {
                    Text(model.options.scope == .bilibili ? "按视频标题认出是哪首歌" : "其他平台的歌只补缺少的封面和歌词，歌名和歌手不变").contentTransition(.opacity)
                }
            }
            Section {
                // 只有视频标题需要换，没有视频时不必问
                if songs.videos > 0 { part(.names, "把视频标题和 UP 主换成歌名和歌手") }
                part(.cover, songs.videos > 0 ? "把视频截图换成专辑封面" : "给还没有封面的歌配上封面")
                part(.lyrics, "给还没有歌词的歌配上歌词和翻译")
            } header: { Text("补全哪些信息") } footer: {
                if !songs.canStart(options: model.options.shared) { Text("至少选一样") }
            }
            Section {
                MoreOptionsRow(isOpen: $showsMore)
                if showsMore {
                    Toggle(isOn: $model.options.redo) {
                        Text("已有的也重新匹配")
                        Text("补错了时使用，保存前可以逐首核对")
                    }
                    Stepper("同时处理 \(model.options.parallelism) 首", value: $model.options.parallelism, in: 1...16)
                }
            } footer: { if showsMore { Text("数值越大越快，匹配途中也能调。网络较差或经常匹配失败时可以调低") } }
            Section {} footer: { Text("在后台进行，不影响播放。可以先关掉，稍后回来核对；你确认之前不会改动任何歌曲") }
        }
        .animation(Motion.gentle, value: model.options.scope)
        .safeAreaInset(edge: .bottom) {
            CurationBar {
                Button { model.start(songs) } label: {
                    (Text("开始匹配") + Text(verbatim: " · ") + Text("\(Int(songs.count(options: model.options.shared))) 首歌曲")).curationLabel()
                }
                .buttonStyle(.borderedProminent)
                .disabled(!songs.canStart(options: model.options.shared))
            }
        }
    }

    private func part(_ part: SyncSongCompletionPart, _ note: LocalizedStringKey) -> some View {
        Toggle(isOn: .init(get: { model.options.parts.contains(part) }, set: { isOn in
            if isOn { model.options.parts.insert(part) } else { model.options.parts.remove(part) }
        })) {
            Text(part.title)
            Text(note)
        }
    }
}

// MARK: 匹配、核对、保存

/// 从开始找到存完用的是同一张列表：找的时候新的在前，找完停下来核对
private struct CompletionList: View {
    let model: CompletionModel
    let state: CompletionState
    let finish: () -> Void
    @State private var opened: String?
    @State private var givesUp = false

    var body: some View {
        List {
            Section {
                if state.isBusy {
                    CompletionProgress(model: model, state: state)
                } else {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(canSave ? "找到 \(state.found) 首可以补" : "没有找到能补的").font(.title2.weight(.bold))
                        Text(canSave ? "保存后会显示在播放页和歌单里，原来的标题和封面可以在歌曲编辑中恢复。平台歌单里的歌，换上的歌名和封面只记在这台设备上" : "还没有改动任何歌曲")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                    if state.wasStopped { Label("已停止匹配，可以先保存找到的歌曲", systemImage: "info.circle").font(.footnote).foregroundStyle(.secondary) }
                }
                if state.stage != .saving { filters }
            }
            .listRowSeparator(.hidden)
            .listRowBackground(Color.clear)
            Section {
                if state.rows.isEmpty { Text("这一类没有歌曲").foregroundStyle(.secondary).frame(maxWidth: .infinity, minHeight: 90).listRowSeparator(.hidden) }
                ForEach(state.rows, id: \.key) { row in
                    CompletionSongRow(model: model, row: row, stage: state.stage, isOpen: opened == row.key && state.stage == .review) {
                        withAnimation(Motion.gentle) { opened = opened == row.key ? nil : row.key }
                    }
                    .listRowBackground(Color.clear)
                }
            } header: { if state.stage == .review, state.found > 0 { selection } }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .safeAreaInset(edge: .bottom) { bar }
    }

    /// 没有直接找到的，换一首再找以后也能存
    private var canSave: Bool { state.found > 0 }

    private var filters: some View {
        let kinds: [(SyncSongCompletionFilter, LocalizedStringKey)] = [(.all, "全部"), (.ready, "可保存"), (.attention, "需核对"), (.rest, "其余")]
        return CurationFilters(kinds: kinds.map { ($0, $1, Int(state.count(filter: $0))) }, selected: state.filter) { model.show($0) }
    }

    private var selection: some View {
        HStack {
            Text("已选 \(state.selected) 首").contentTransition(.numericText())
            Spacer()
            Button(state.isAllSelected ? "取消全选" : "全选") { model.selectAll(!state.isAllSelected) }
        }
        .font(.subheadline)
        .monospacedDigit()
        .textCase(nil)
    }

    @ViewBuilder
    private var bar: some View {
        switch state.stage {
        case .analyzing:
            stopping("停止匹配", note: "在后台进行，不影响播放。可以先关掉，稍后回来核对；你确认之前不会改动任何歌曲")
        case .saving:
            stopping("停止保存", note: "在后台进行，可以先关掉面板")
        default:
            CurationBar {
                if canSave {
                    Button { givesUp = true } label: { Text("放弃").curationLabel() }.buttonStyle(.bordered)
                        .confirmationDialog("不保存了？", isPresented: $givesUp, titleVisibility: .visible) {
                            Button("放弃", role: .destructive) { model.close() }
                        } message: { Text("找到的结果不会保留，下次要重新找。歌曲保持原样。") }
                    Button { model.save() } label: { Text("保存 \(state.selected) 首").curationLabel() }.buttonStyle(.borderedProminent).disabled(state.selected == 0)
                } else {
                    Button(action: finish) { Text("完成").curationLabel() }.buttonStyle(.borderedProminent)
                }
            }
        }
    }

    private func stopping(_ title: LocalizedStringKey, note: LocalizedStringKey) -> some View {
        CurationBar(note: note) { Button { model.stop() } label: { Text(title).curationLabel() }.buttonStyle(.bordered) }
    }
}

/// 做到第几首，每一段颜色是一种结果
private struct CompletionProgress: View {
    let model: CompletionModel
    let state: CompletionState

    var body: some View {
        let isSaving = state.stage == .saving
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .firstTextBaseline) {
                Text(isSaving ? "正在保存 \(state.done) / \(state.total)" : "正在匹配 \(state.done) / \(state.total)")
                Spacer()
                Text(state.progress, format: .percent.precision(.fractionLength(0))).foregroundStyle(.tint)
            }
            .font(.headline.monospacedDigit())
            .contentTransition(.numericText())
            OutcomeBar(parts: outcomes.map { ($0.count, $0.color) }, total: state.total)
                .accessibilityHidden(true)
            if !isSaving {
                HStack(spacing: 16) {
                    ForEach(Array(outcomes.enumerated()), id: \.offset) { _, outcome in
                        HStack(spacing: 6) {
                            Circle().fill(outcome.color).frame(width: 8, height: 8)
                            Text(outcome.text).contentTransition(.numericText())
                        }
                    }
                }
                .font(.footnote.monospacedDigit())
                .foregroundStyle(.secondary)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
                Stepper("同时处理 \(Int(state.parallelism)) 首", value: .init(get: { Int(state.parallelism) }, set: { model.setParallelism($0) }), in: 1...16).font(.subheadline)
            }
        }
        .padding(18)
        .background(.fill.quaternary, in: .rect(cornerRadius: 20, style: .continuous))
        .padding(.vertical, 4)
    }

    private struct Outcome { let count: Int32; let text: LocalizedStringKey; let color: AnyShapeStyle }

    private var outcomes: [Outcome] {
        if state.stage == .saving {
            return [.init(count: state.done - state.failed, text: "", color: AnyShapeStyle(.tint)), .init(count: state.failed, text: "", color: AnyShapeStyle(.red))]
        }
        return [
            .init(count: state.found, text: "已找到 \(state.found)", color: AnyShapeStyle(.tint)),
            .init(count: state.complete, text: "无需补全 \(state.complete)", color: AnyShapeStyle(.green)),
            .init(count: state.unmatched, text: "未找到 \(state.unmatched)", color: AnyShapeStyle(.secondary))
        ]
    }
}

private struct OutcomeBar: View {
    let parts: [(count: Int32, color: AnyShapeStyle)]
    let total: Int32

    var body: some View {
        GeometryReader { space in
            HStack(spacing: 0) {
                ForEach(Array(parts.enumerated()), id: \.offset) { _, part in
                    Rectangle().fill(part.color).frame(width: space.size.width * CGFloat(part.count) / CGFloat(max(total, 1)))
                }
            }
        }
        .frame(height: 8)
        .background(.fill.tertiary)
        .clipShape(.capsule)
    }
}

// MARK: 完成

private struct CompletionResult: View {
    let model: CompletionModel
    let state: CompletionState
    let finish: () -> Void

    var body: some View {
        let failed = state.rows.filter { $0.phase == .failed }
        List {
            VStack(spacing: 14) {
                if failed.isEmpty, !state.covers.isEmpty {
                    FinishedCovers(covers: state.covers)
                } else {
                    Image(systemName: failed.isEmpty ? "checkmark.circle.fill" : "exclamationmark.circle.fill").font(.system(size: 54)).foregroundStyle(failed.isEmpty ? Color.green : .orange)
                }
                Text(state.wasStopped ? "已停止保存" : "补全完成").font(.title3.weight(.semibold))
                Text(failed.isEmpty ? "已补全 \(Int(state.saved)) 首歌曲" : "成功 \(state.saved) 首，失败 \(state.failed) 首").font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 24)
            .listRowSeparator(.hidden)
            .listRowBackground(Color.clear)
            ForEach(failed, id: \.key) { CompletionSongRow(model: model, row: $0, stage: state.stage, isOpen: false) {}.listRowBackground(Color.clear) }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .haptic(.success, trigger: state.saved)
        .safeAreaInset(edge: .bottom) {
            CurationBar {
                if !failed.isEmpty { Button { model.retry() } label: { Text("重试失败项").curationLabel() }.buttonStyle(.bordered) }
                Button(action: finish) { Text("完成").curationLabel() }.buttonStyle(.borderedProminent)
            }
        }
    }
}

/// 这次换上的几张封面，扇形摊开
private struct FinishedCovers: View {
    let covers: [String]
    @State private var isOpen = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack {
            ForEach(Array(covers.enumerated()), id: \.offset) { index, cover in
                let place = Double(index) - Double(covers.count - 1) / 2
                CoverImage(reference: cover, size: 96, cornerRadius: 14)
                    .shadow(color: .black.opacity(0.18), radius: 10, y: 5)
                    .rotationEffect(.degrees(isOpen ? place * 9 : 0))
                    .offset(x: isOpen ? place * 42 : 0, y: isOpen ? abs(place) * 7 : 0)
            }
        }
        .frame(height: 136)
        .accessibilityHidden(true)
        .onAppear { withAnimation(reduceMotion ? nil : Motion.cover.delay(0.15)) { isOpen = true } }
    }
}

extension SyncSongCompletionPart {
    var title: LocalizedStringKey {
        switch self {
        case .names: "歌名和歌手"
        case .cover: "封面"
        default: "歌词"
        }
    }
}
