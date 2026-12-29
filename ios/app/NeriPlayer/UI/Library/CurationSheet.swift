import NeriCore
import SwiftUI

/// 给一整张列表的文件补上歌词和封面，核对以后再写。安卓叫“词图管理”
struct CurationSheet: View {
    let songs: [Song]
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let model = app.curation
        NavigationStack {
            Group {
                if let state = model.state {
                    switch state.stage {
                    case .review: CurationReview(model: model, state: state)
                    case .finished: CurationResult(model: model, state: state)
                    default: CurationProgress(model: model, state: state)
                    }
                } else {
                    CurationSetup(model: model, songs: songs)
                }
            }
            .animation(Motion.gentle, value: model.state?.stage)
            .navigationTitle("补全歌词和封面")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } } }
        }
        .presentationDetents([.large])
        // 全写好了，下次打开重新选；还在跑的、没核对完的、有几首没写成还能重试的留着
        .onDisappear { if let state = model.state, state.stage == .finished, state.failed == 0 { model.close() } }
    }
}

extension CurationState {
    var fraction: Double {
        stage == .applying ? Double(applied + failed) / Double(max(applyTotal, 1)) : Double(analyzed) / Double(max(total, 1))
    }
}

// MARK: 选做什么

private struct CurationSetup: View {
    @Bindable var model: CurationModel
    let songs: [Song]
    @Environment(AppModel.self) private var app
    @State private var count: Int?
    @State private var showsMore = false

    var body: some View {
        Group {
            if count == 0 {
                ContentUnavailableView {
                    Label("这里没有存在本机的歌", systemImage: "wand.and.sparkles")
                } description: { Text("歌词和封面会写进歌曲文件里。先把歌下载下来，或者导入自己的文件，再来补全。") }
            } else { form }
        }
        .task {
            await model.loadOptions()
            count = await app.downloads.files(of: songs).count
        }
    }

    private var form: some View {
        Form {
            Section {
                Picker("歌词", selection: $model.options.lyrics) {
                    Text("只补没有歌词的").tag(SyncLocalCurationLyricMode.fillMissing)
                    Text("全部重新找一遍").tag(SyncLocalCurationLyricMode.rematchAll)
                    Text("把应用里的歌词写进文件").tag(SyncLocalCurationLyricMode.reembedCurrent)
                    Text("不处理").tag(SyncLocalCurationLyricMode.skip)
                }
                .pickerStyle(.inline)
                .labelsHidden()
            } header: { Text("歌词") } footer: { Text(lyricNote) }
            Section {
                Picker("封面", selection: $model.options.covers) {
                    Text("只补没有封面的").tag(SyncLocalCurationCoverMode.fillMissing)
                    Text("全部换成新的").tag(SyncLocalCurationCoverMode.replaceAll)
                    Text("不处理").tag(SyncLocalCurationCoverMode.skip)
                }
                .pickerStyle(.inline)
                .labelsHidden()
            } header: { Text("封面") } footer: { Text(coverNote) }
            Section {
                MoreOptionsRow(isOpen: $showsMore)
            }
            if showsMore, model.options.covers != .skip {
                Section {
                    Picker("封面尺寸", selection: $model.options.size) {
                        Text(verbatim: "500 px").tag(SyncEmbeddedCoverSizePreset.compact)
                        Text(verbatim: "1000 px").tag(SyncEmbeddedCoverSizePreset.standard)
                        Text("原图").tag(SyncEmbeddedCoverSizePreset.original)
                    }
                    toggle("使用文件夹封面", "优先读取同目录的 cover、folder 或 front 图片", $model.options.usesFolderCover)
                    toggle("在线匹配封面", "文件夹中没有封面时，使用与歌词同一曲目的封面", $model.options.usesOnlineCover)
                } footer: { Text("车机与蓝牙设备建议 500 px，体积更小，兼容性最好") }
            }
            if showsMore {
                Section {
                    Stepper("同时搜索 \(model.options.searching) 首", value: $model.options.searching, in: 1...16)
                    Stepper("同时写入 \(model.options.writing) 首", value: $model.options.writing, in: 1...16)
                } header: { Text("并行处理") } footer: { Text("数值越大越快；网络较差、频繁匹配失败时可以调低") }
            }
            Section {} footer: { Text(model.options.isUseful ? "分析在后台进行，不影响播放；可以关闭面板，稍后回来核对" : model.options.hasWork ? "要补封面，至少打开一种封面来源" : "歌词和封面都选了“不处理”，至少留一样") }
        }
        .animation(Motion.gentle, value: model.options.covers)
        .safeAreaInset(edge: .bottom) {
            CurationBar {
                Button { model.start(songs) } label: {
                    Group {
                        if let count { Text("开始分析 · \(count) 首") } else { Text("开始分析") }
                    }
                    .curationLabel()
                }
                .buttonStyle(.borderedProminent)
                .disabled(count == nil || !model.options.isUseful || model.isStarting)
            }
        }
    }

    private func toggle(_ title: LocalizedStringKey, _ note: LocalizedStringKey, _ isOn: Binding<Bool>) -> some View {
        Toggle(isOn: isOn) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                Text(note).font(.footnote).foregroundStyle(.secondary)
            }
        }
    }

    private var lyricNote: LocalizedStringKey {
        switch model.options.lyrics {
        case .skip: "不修改歌曲文件内的歌词"
        case .rematchAll: "全部重新在线匹配，用于纠正错误歌词，写入前可以逐首核对"
        case .reembedCurrent: "不联网，把当前显示的歌词重新写入文件，适合在歌词编辑器修正后同步到文件"
        default: "只处理文件内还没有歌词的歌曲；已有 .lrc 或保存过的歌词直接嵌入，其余在线匹配"
        }
    }

    private var coverNote: LocalizedStringKey {
        switch model.options.covers {
        case .skip: "不修改歌曲文件内的封面"
        case .replaceAll: "用新封面替换已有的内嵌封面，原封面会自动备份"
        default: "只为没有内嵌封面的歌曲补全"
        }
    }
}

// MARK: 进度

private struct CurationProgress: View {
    let model: CurationModel
    let state: CurationState
    @State private var height: CGFloat = 0

    var body: some View {
        let isWriting = state.stage == .applying
        // 横过来或者字很大时一屏放不下，要能往下滑
        ScrollView {
            progress(isWriting).frame(minHeight: height)
        }
        .scrollBounceBehavior(.basedOnSize)
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        .animation(Motion.gentle, value: state.fraction)
        .safeAreaInset(edge: .bottom) {
            CurationBar(note: isWriting ? "会等正在写入的歌曲完成后停止" : "分析在后台进行，不影响播放；可以关闭面板，稍后回来核对") {
                Button { model.stop() } label: { Text(isWriting ? "停止写入" : "停止分析").curationLabel() }.buttonStyle(.bordered)
            }
        }
    }

    private func progress(_ isWriting: Bool) -> some View {
        VStack(spacing: 28) {
            Spacer(minLength: 0)
            ZStack {
                Circle().stroke(.quaternary, lineWidth: 10)
                Circle().trim(from: 0, to: max(0.004, state.fraction)).stroke(.tint, style: .init(lineWidth: 10, lineCap: .round)).rotationEffect(.degrees(-90))
                Text(state.fraction, format: .percent.precision(.fractionLength(0))).font(.system(size: 40, weight: .semibold, design: .rounded).monospacedDigit()).contentTransition(.numericText())
            }
            .frame(width: 176, height: 176)
            VStack(spacing: 8) {
                Text(isWriting ? "正在写入 \(state.applied + state.failed) / \(state.applyTotal)" : "正在分析 \(state.analyzed) / \(state.total)")
                    .font(.headline.monospacedDigit())
                    .contentTransition(.numericText())
                Text(verbatim: state.current.map { "\($0.title) · \($0.artist)" } ?? " ").font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
            }
            if !isWriting { CurationCounts(state: state) }
            Spacer(minLength: 0)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 24)
        .frame(maxWidth: .infinity)
    }
}

private struct CurationCounts: View {
    let state: CurationState

    var body: some View {
        let items: [(LocalizedStringKey, Int32)] = [("可写入", state.ready), ("已完整", state.complete), ("未找到", state.unmatched), ("不支持", state.unsupported)]
        HStack(spacing: 0) {
            ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                VStack(spacing: 4) {
                    Text(verbatim: "\(item.1)").font(.title3.weight(.semibold).monospacedDigit()).contentTransition(.numericText())
                    Text(item.0).font(.caption).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
                }
                .frame(maxWidth: .infinity)
                .accessibilityElement(children: .combine)
            }
        }
        .padding(.vertical, 14)
        .background(.fill.quaternary, in: .rect(cornerRadius: 18, style: .continuous))
        .frame(maxWidth: 460)
    }
}

// MARK: 核对

private struct CurationReview: View {
    let model: CurationModel
    let state: CurationState
    @State private var group = SyncCurationGroup.all
    @State private var opened: String?
    @State private var confirms = false
    @State private var givesUp = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let shown = state.rows.filter { $0.belongs(group: group) }
        let writable = state.ready + state.failed
        List {
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    Text(writable > 0 ? "找到 \(writable) 首可以补" : "没有找到能补的").font(.title2.weight(.bold))
                    Text(writable > 0 ? "核对一下，没问题就写进文件" : "歌名或歌手写错时常常找不到，改对以后再试一次").font(.subheadline).foregroundStyle(.secondary)
                }
                .padding(.bottom, 4)
                if state.wasStopped { Label("已停止分析，可以先处理已分析的歌曲", systemImage: "info.circle").font(.footnote).foregroundStyle(.secondary) }
                groups
            }
            .listRowSeparator(.hidden)
            .listRowBackground(Color.clear)
            Section {
                if shown.isEmpty { Text("这一类没有歌曲").foregroundStyle(.secondary).frame(maxWidth: .infinity, minHeight: 90).listRowSeparator(.hidden) }
                ForEach(shown, id: \.key) { row in
                    CurationSongRow(model: model, row: row, isOpen: opened == row.key) {
                        withAnimation(Motion.gentle) { opened = opened == row.key ? nil : row.key }
                    }
                    .listRowBackground(Color.clear)
                }
            } header: {
                if writable > 0 {
                    HStack {
                        Text("已选 \(state.selected) 首")
                        if state.bytesDelta != 0 {
                            let size = abs(state.bytesDelta).formatted(.byteCount(style: .file))
                            Text(state.bytesDelta > 0 ? "· 预计增加 \(size)" : "· 预计减少 \(size)")
                        }
                        Spacer()
                        Button(state.isAllSelected ? "取消全选" : "全选") { model.selectAll(!state.isAllSelected) }
                    }
                    .font(.subheadline)
                    .monospacedDigit()
                    .textCase(nil)
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .safeAreaInset(edge: .bottom) {
            CurationBar {
                if writable > 0 {
                    Button { givesUp = true } label: { Text("放弃").curationLabel() }.buttonStyle(.bordered)
                        .confirmationDialog("不写进文件了？", isPresented: $givesUp, titleVisibility: .visible) {
                            Button("放弃", role: .destructive) { model.close() }
                        } message: { Text("找到的歌词和封面不会保留，下次要重新找。") }
                    Button { confirms = true } label: { Text("写入 \(state.selected) 首").curationLabel() }.buttonStyle(.borderedProminent).disabled(state.selected == 0)
                        .confirmationDialog("写入 \(state.selected) 首歌曲？", isPresented: $confirms, titleVisibility: .visible) {
                            Button("写入") { model.apply() }
                        } message: { Text("将直接修改音频文件的标签。原封面会自动备份，可在编辑歌曲信息中恢复；正在播放的歌曲会放到最后写入。") }
                } else {
                    Button {
                        model.close()
                        dismiss()
                    } label: { Text("完成").curationLabel() }.buttonStyle(.borderedProminent)
                }
            }
        }
    }

    private var groups: some View {
        let kinds: [(SyncCurationGroup, LocalizedStringKey)] = [(.all, "全部"), (.ready, "待写入"), (.attention, "需核对"), (.skipped, "无需处理")]
        return CurationFilters(kinds: kinds.map { kind, name in (kind, name, state.rows.count { $0.belongs(group: kind) }) }, selected: group) { group = $0 }
    }
}

private struct CurationSongRow: View {
    let model: CurationModel
    let row: CurationRow
    var isOpen = false
    /// 写完以后只看结果，不能再展开
    var toggle: (() -> Void)?

    private var canChoose: Bool { toggle != nil && (row.phase == .ready || row.phase == .failed) }
    private var isPicked: Bool { row.writesLyric || row.writesCover }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                CurationCheck(title: "写入这首歌", isOn: isPicked) {
                    let isOn = !isPicked
                    if row.lyric != nil { model.setLyric(row, isOn) }
                    if row.cover != nil { model.setCover(row, isOn) }
                }
                .disabled(!canChoose)
                .opacity(canChoose ? 1 : 0)
                Button { toggle?() } label: {
                    HStack(spacing: 12) {
                        CoverImage(reference: row.cover?.reference ?? row.song.coverUrl, size: 48, cornerRadius: 7)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(row.song.title).lineLimit(1)
                            Text(row.song.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                            summary.font(.caption).foregroundStyle(row.phase == .failed ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary)).lineLimit(1)
                        }
                        Spacer(minLength: 0)
                        if row.belongs(group: .attention) { Text("需核对").font(.caption.weight(.medium)).foregroundStyle(.orange) }
                        if canChoose { Image(systemName: "chevron.down").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).rotationEffect(.degrees(isOpen ? 180 : 0)) }
                    }
                    .contentShape(.rect)
                }
                .disabled(!canChoose)
            }
            if isOpen { CurationDetail(model: model, row: row).padding(.leading, 36).transition(.opacity) }
        }
        .buttonStyle(.plain)
        .opacity(canChoose || toggle == nil ? 1 : 0.6)
    }

    private var summary: Text {
        switch row.phase {
        case .queued: Text("等待分析")
        case .complete: Text("歌词和封面都有了")
        case .noMatch: Text("没有找到合适的")
        case .unsupported: Text("无法读取标签，格式不支持或文件不可读")
        case .applied: Text("已写入")
        case .failed: Text(row.failure.curationText)
        default:
            Text(verbatim: [
                row.lyric.map { String(localized: "歌词") + " " + $0.sourceName },
                row.cover.map { String(localized: "封面") + " " + $0.originName }
            ].compactMap(\.self).joined(separator: " · "))
        }
    }
}

/// 展开以后：写不写歌词、写不写封面、长什么样，以及别的候选
private struct CurationDetail: View {
    let model: CurationModel
    let row: CurationRow

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if let lyric = row.lyric {
                VStack(alignment: .leading, spacing: 8) {
                    Toggle(isOn: .init(get: { row.writesLyric }, set: { model.setLyric(row, $0) })) {
                        HStack(spacing: 6) {
                            Text("写入歌词")
                            if lyric.source != nil { CurationTrust(level: lyric.confidence) }
                            if lyric.hasWordTiming { Badge(String(localized: "逐字")) }
                            if lyric.hasTranslation { Badge(String(localized: "翻译")) }
                        }
                    }
                    if lyric.source != nil { Text("匹配到：\(lyric.title) - \(lyric.artist)").font(.footnote).foregroundStyle(.secondary) }
                    if lyric.fitsDuration { Text("歌词时间轴未超出歌曲时长").font(.footnote).foregroundStyle(.secondary) }
                    LyricPreview(lines: lyric.preview(lines: 4))
                }
            }
            if let cover = row.cover {
                HStack(spacing: 12) {
                    CoverImage(reference: cover.reference, size: 64, cornerRadius: 9).accessibilityLabel("待嵌入封面预览")
                    Toggle(isOn: .init(get: { row.writesCover }, set: { model.setCover(row, $0) })) {
                        VStack(alignment: .leading, spacing: 3) {
                            HStack(spacing: 6) {
                                Text("写入封面")
                                if cover.origin == .online { CurationTrust(level: cover.confidence) }
                            }
                            Text(verbatim: "\(cover.width)×\(cover.height) · \(Int64(cover.bytes).formatted(.byteCount(style: .file)))").font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                }
            }
            if !row.alternatives.isEmpty {
                Text("其他候选").font(.subheadline.weight(.semibold))
                ForEach(Array(row.alternatives.enumerated()), id: \.offset) { index, lyric in
                    VStack(alignment: .leading, spacing: 6) {
                        HStack(spacing: 6) {
                            Text(verbatim: "\(lyric.title) - \(lyric.artist)").font(.subheadline).lineLimit(1)
                            Spacer(minLength: 8)
                            Button("改用这个结果") { withAnimation(Motion.gentle) { model.choose(index, for: row) } }.buttonStyle(.bordered).buttonBorderShape(.capsule).controlSize(.small).oneLine()
                        }
                        HStack(spacing: 6) {
                            Text(verbatim: lyric.sourceName).font(.footnote).foregroundStyle(.secondary)
                            CurationTrust(level: lyric.confidence)
                            if lyric.hasWordTiming { Badge(String(localized: "逐字")) }
                        }
                        LyricPreview(lines: lyric.preview(lines: 2))
                    }
                }
            }
        }
        .padding(.bottom, 6)
    }
}

// MARK: 完成

private struct CurationResult: View {
    let model: CurationModel
    let state: CurationState
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let failed = state.rows.filter { $0.phase == .failed }
        List {
            VStack(spacing: 10) {
                Image(systemName: failed.isEmpty ? "checkmark.circle.fill" : "exclamationmark.circle.fill").font(.system(size: 54)).foregroundStyle(failed.isEmpty ? Color.green : .orange)
                Text(state.wasStopped ? "已停止写入" : "写入完成").font(.title3.weight(.semibold))
                Text("成功 \(state.written) 首，失败 \(state.failed) 首").font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
                if state.kept > 0 { Text("你后来自己改过歌词的没有覆盖：\(state.kept) 首").font(.footnote.monospacedDigit()).foregroundStyle(.secondary).multilineTextAlignment(.center) }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 24)
            .listRowSeparator(.hidden)
            .listRowBackground(Color.clear)
            ForEach(failed, id: \.key) { CurationSongRow(model: model, row: $0).listRowBackground(Color.clear) }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .haptic(.success, trigger: state.applied)
        .safeAreaInset(edge: .bottom) {
            CurationBar {
                if !failed.isEmpty { Button { model.retry() } label: { Text("重试失败项").curationLabel() }.buttonStyle(.bordered) }
                Button {
                    model.close()
                    dismiss()
                } label: { Text("完成").curationLabel() }
                    .buttonStyle(.borderedProminent)
            }
        }
    }
}

extension CurationLyric {
    fileprivate var sourceName: String { source.map { String(localized: $0.displayName) } ?? String(localized: "已有歌词") }
}

extension CurationCover {
    fileprivate var originName: String { origin == .folder ? String(localized: "文件夹封面") : String(localized: "在线封面") }
}

extension SyncLocalCurationFailure? {
    fileprivate var curationText: LocalizedStringKey {
        switch self {
        case .coverPrepare: "封面准备失败"
        case .coverWrite: "封面写入失败"
        case .fileWrite: "写入音频文件失败"
        default: "歌词写入失败"
        }
    }
}
