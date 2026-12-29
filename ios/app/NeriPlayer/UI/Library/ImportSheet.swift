import NeriCore
import Observation
import SwiftUI

/// 一次导入的全部状态：识别文字、逐首匹配、保存
@Observable
final class ImportModel {
    enum Step { case input, review, done }

    @ObservationIgnored private let app: AppModel
    @ObservationIgnored private var matching: NeriCore.Subscription?
    @ObservationIgnored private var parsing: Task<Void, Never>?

    private(set) var step = Step.input
    var text = "" { didSet { if text != oldValue { parse() } } }
    var order = ImportOrder.auto_ { didSet { if order != oldValue { parse() } } }
    var firstLineIsSong = false { didSet { if firstLineIsSong != oldValue { parse() } } }
    private(set) var preview: ImportPreview?

    private(set) var isOpening = false
    private(set) var isMatching = false
    /// 没匹配完就让它停下了
    private(set) var wasStopped = false
    private(set) var total = 0
    private(set) var truncated = 0
    private(set) var failedLinks = 0
    private(set) var items: [ImportItem] = []
    /// 要导入的歌各自选了哪个音源，没有的就是不导入
    private(set) var picks: [Int32: ImportChoice] = [:]
    /// 用户自己换过的音源，取消勾选再勾上时还是它
    @ObservationIgnored private var chosen: [Int32: ImportChoice] = [:]
    /// 每开始或停一次就加一。读链接时就关掉了页面，读出来以后不能再往下匹配
    @ObservationIgnored private var turn = 0
    var name = ""

    private(set) var saved: Int?
    /// 用户不要这次导入了
    @ObservationIgnored private var isAbandoned = false
    private(set) var result: ImportResult?
    var failure: LocalizedStringResource?

    init(app: AppModel) { self.app = app }

    // MARK: 识别

    private func parse() {
        parsing?.cancel()
        failure = nil
        let text = text, order = order, firstLineIsSong = firstLineIsSong
        guard !text.trimmed.isEmpty else { return preview = nil }
        parsing = Task {
            // 粘贴之外也可能在打字，停一下再认
            try? await Task.sleep(for: .milliseconds(200))
            guard !Task.isCancelled, let found = try? await app.core.imports.preview(text: text, order: order, firstLineIsSong: firstLineIsSong) else { return }
            if !Task.isCancelled { preview = found }
        }
    }

    // MARK: 匹配

    func start() {
        guard !isOpening else { return }
        isOpening = true
        turn += 1
        let mine = turn
        failure = nil
        Task {
            defer { isOpening = false }
            do {
                let session = try await app.core.imports.open(text: text, order: order, firstLineIsSong: firstLineIsSong)
                guard mine == turn else { return }
                guard session.total > 0 else {
                    return failure = session.failedLinks > 0 ? "链接读取失败，歌单可能未公开或链接已失效" : "未识别到可导入的歌曲"
                }
                total = Int(session.total)
                truncated = Int(session.truncated)
                failedLinks = Int(session.failedLinks)
                name = session.name.isEmpty ? String(localized: "导入的歌单") : String(session.name.prefix(10))
                items = []
                picks = [:]
                chosen = [:]
                wasStopped = false
                isMatching = true
                step = .review
                matching = app.core.imports.match(
                    session: session,
                    onItem: { item in MainActor.assumeIsolated { if mine == self.turn { self.add(item) } } },
                    onEnd: { MainActor.assumeIsolated { if mine == self.turn { self.isMatching = false } } }
                )
            } catch { if !error.isCancellation { failure = error.kind.text } }
        }
    }

    private func add(_ item: ImportItem) {
        let at = items.firstIndex { $0.index > item.index } ?? items.endIndex
        items.insert(item, at: at)
        if item.isSelectedByDefault { picks[item.index] = item.choices.first }
    }

    func stop() {
        turn += 1
        matching?.cancel()
        matching = nil
        if isMatching { wasStopped = true }
        isMatching = false
    }

    /// 都补齐了，正在写进歌单。一口气写完，这时不能再放弃
    var isWriting: Bool { saved.map { $0 >= picks.count } ?? false }

    /// 正在补封面和歌名时也不再往歌单里写
    func abandon() {
        isAbandoned = true
        stop()
    }

    func pick(_ choice: ImportChoice?, for item: ImportItem) {
        picks[item.index] = choice
        if let choice { chosen[item.index] = choice }
    }

    /// 勾上时会用哪一个。没勾上的那几行也照它显示
    func usual(_ item: ImportItem) -> ImportChoice? { chosen[item.index] ?? item.choices.first }

    func toggle(_ item: ImportItem) { picks[item.index] = picks[item.index] == nil ? usual(item) : nil }

    func pickAll(_ isOn: Bool) {
        for item in items where isOn != (picks[item.index] != nil) { picks[item.index] = isOn ? usual(item) : nil }
    }

    // MARK: 保存

    func save() {
        stop()
        let chosen = items.compactMap { item in picks[item.index].map { ImportPick(item: item, choice: $0) } }
        guard !chosen.isEmpty else { return failure = "请选择要导入的歌曲" }
        saved = 0
        isAbandoned = false
        failure = nil
        let name = name
        Task {
            defer { saved = nil }
            do {
                result = try await app.core.imports.save(name: name, picks: chosen) { done in
                    MainActor.assumeIsolated {
                        self.saved = done.intValue
                        return KotlinBoolean(bool: !self.isAbandoned)
                    }
                }
                step = .done
            } catch {
                guard !error.isCancellation else { return }
                failure = error.kind == .nameTaken ? "该名称为系统歌单保留，请使用其他名称" : error.kind.text
            }
        }
    }

    func restart() {
        stop()
        text = ""
        result = nil
        items = []
        picks = [:]
        step = .input
    }
}

/// 从剪贴板里的歌名列表或歌单链接导入，逐首找到能播的音源
struct ImportSheet: View {
    @State private var model: ImportModel
    @State private var confirmsLeave = false
    @Environment(\.dismiss) private var dismiss

    init(app: AppModel) { _model = State(initialValue: ImportModel(app: app)) }

    var body: some View {
        NavigationStack {
            Group {
                switch model.step {
                case .input: ImportInput(model: model)
                case .review: ImportReview(model: model)
                case .done: ImportDone(model: model)
                }
            }
            .animation(Motion.gentle, value: model.step)
            .navigationTitle("导入歌单")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if model.step != .done {
                        Button("取消") { if model.step == .review { confirmsLeave = true } else { dismiss() } }
                            .disabled(model.isWriting)
                            .confirmationDialog("放弃本次导入？", isPresented: $confirmsLeave, titleVisibility: .visible) {
                                Button("放弃", role: .destructive) {
                                    model.abandon()
                                    dismiss()
                                }
                                Button("继续导入", role: .cancel) {}
                            } message: { Text("已完成的匹配结果将不会保留。") }
                    }
                }
            }
        }
        .presentationDetents([.large])
        .interactiveDismissDisabled(model.step == .review || model.isOpening || (model.step != .done && !model.text.trimmed.isEmpty))
        .onDisappear { model.stop() }
    }
}

private struct ImportInput: View {
    @Bindable var model: ImportModel
    @FocusState private var isFocused: Bool

    var body: some View {
        Form {
            Section {
                TextEditor(text: $model.text)
                    .frame(height: 190)
                    .overlay(alignment: .topLeading) {
                        if model.text.isEmpty {
                            Text("每行一首歌曲：歌名 - 歌手，也可粘贴歌单链接").foregroundStyle(.tertiary).padding(.top, 8).padding(.leading, 5).allowsHitTesting(false)
                        }
                    }
                    .padding(.horizontal, -5)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .focused($isFocused)
                HStack {
                    PasteButton(payloadType: String.self) { texts in
                        let text = texts.first ?? ""
                        Task { @MainActor in model.text = text }
                    }
                    Spacer()
                    if !model.text.isEmpty { Button("清空", role: .destructive) { model.text = "" }.buttonStyle(.borderless) }
                }
            } footer: { Text("支持网易云音乐的歌单和专辑，以及哔哩哔哩的公开收藏夹和视频") }
            if let preview = model.preview { found(preview) }
        }
        // 正在读的是点下去那一刻的内容，这时改了也不算数
        .disabled(model.isOpening)
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 8) {
                if let failure = model.failure { Text(failure).font(.footnote).foregroundStyle(.red) }
                Button {
                    isFocused = false
                    model.start()
                } label: {
                    HStack(spacing: 8) {
                        if model.isOpening { ProgressView() }
                        Text(model.isOpening && (model.preview?.linkCount ?? 0) > 0 ? "正在读取歌单链接" : "开始匹配").fontWeight(.semibold)
                    }
                    .frame(maxWidth: .infinity)
                    .frame(height: 34)
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
                .disabled(model.isOpening || model.preview.map { $0.lines.isEmpty && $0.linkCount == 0 } ?? true)
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            .background(.bar)
        }
    }

    @ViewBuilder
    private func found(_ preview: ImportPreview) -> some View {
        Section {
            if preview.lines.isEmpty, preview.linkCount == 0 {
                Text("未识别到歌曲，请检查内容格式").foregroundStyle(.secondary)
            }
            if preview.linkCount > 0 { Label("\(preview.linkCount) 个歌单链接", systemImage: "link") }
            ForEach(Array(preview.lines.prefix(4).enumerated()), id: \.offset) { _, line in
                HStack {
                    Text(line.title).lineLimit(1)
                    Spacer(minLength: 12)
                    Text(line.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                }
            }
            if preview.lines.count > 4 { Text("另有 \(preview.lines.count - 4) 首").foregroundStyle(.secondary) }
        } header: { if !preview.lines.isEmpty { Text("\(preview.lines.count) 首歌曲") } } footer: {
            VStack(alignment: .leading, spacing: 4) {
                if preview.linkCount > 0 { Text("链接中的歌曲将在开始匹配后读取") }
                if preview.duplicates > 0 { Text("已去除 \(preview.duplicates) 首重复歌曲") }
                if preview.truncated > 0 { Text("超出数量上限，末尾 \(preview.truncated) 首不会导入") }
            }
        }
        if !preview.lines.isEmpty {
            Section {
                Picker("每行顺序", selection: $model.order) {
                    Text("自动判断").tag(ImportOrder.auto_)
                    Text("歌名在前").tag(ImportOrder.titleFirst)
                    Text("歌手在前").tag(ImportOrder.artistFirst)
                }
                if !preview.leadingTitle.isEmpty {
                    Toggle(isOn: .init(get: { !model.firstLineIsSong }, set: { model.firstLineIsSong = !$0 })) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("首行作为歌单名称")
                            Text(preview.leadingTitle).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
                        }
                    }
                }
            }
        }
    }
}

private struct ImportReview: View {
    private enum Filter: CaseIterable { case all, doubtful, unmatched }

    @Bindable var model: ImportModel
    @State private var filter = Filter.all
    @State private var choosing: ImportItem?
    @Environment(AppModel.self) private var app

    var body: some View {
        let doubtful = model.items.filter { ($0.choices.first?.isDoubtful ?? false) }, unmatched = model.items.filter(\.choices.isEmpty)
        let shown = switch filter { case .all: model.items; case .doubtful: doubtful; case .unmatched: unmatched }
        List {
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Text(model.isMatching ? "正在匹配歌曲" : model.wasStopped ? "已停止匹配" : "匹配完成").font(.headline)
                        Spacer()
                        Text("\(model.items.count) / \(model.total)").font(.subheadline.monospacedDigit()).foregroundStyle(.secondary).contentTransition(.numericText())
                        if model.isMatching { Button("停止") { model.stop() }.buttonStyle(.bordered).buttonBorderShape(.capsule).controlSize(.small).oneLine() }
                    }
                    ProgressView(value: Double(model.items.count), total: Double(max(model.total, 1)))
                }
                .padding(.vertical, 4)
                if model.failedLinks > 0 { Label("\(model.failedLinks) 个链接读取失败，歌单可能未公开或链接已失效", systemImage: "exclamationmark.triangle").font(.footnote).foregroundStyle(.orange) }
                if model.truncated > 0 { Label("超出数量上限，末尾 \(model.truncated) 首不会导入", systemImage: "info.circle").font(.footnote).foregroundStyle(.secondary) }
                Picker("筛选", selection: $filter) {
                    Text("全部").tag(Filter.all)
                    Text("待确认 \(doubtful.count)").tag(Filter.doubtful)
                    Text("未匹配 \(unmatched.count)").tag(Filter.unmatched)
                }
                .pickerStyle(.segmented)
            }
            Section {
                if shown.isEmpty, !model.isMatching { Text("暂无歌曲").foregroundStyle(.secondary) }
                ForEach(shown, id: \.index) { row($0) }
            } header: {
                HStack {
                    Text("已选 \(model.picks.count) 首")
                    Spacer()
                    let isAll = model.picks.count == model.items.count - unmatched.count
                    if model.items.count > unmatched.count { Button(isAll ? "全不选" : "全选") { model.pickAll(!isAll) }.font(.subheadline) }
                }
                .textCase(nil)
            }
        }
        .listStyle(.insetGrouped)
        // 已经在写了，这时改选哪首都不算数
        .disabled(model.saved != nil)
        .safeAreaInset(edge: .bottom) { bar }
        .sheet(item: .init(get: { choosing.map(Choosing.init) }, set: { choosing = $0?.item })) { ChoiceSheet(model: model, item: $0.item) }
    }

    private struct Choosing: Identifiable {
        let item: ImportItem
        var id: Int32 { item.index }
    }

    private func row(_ item: ImportItem) -> some View {
        let choice = model.picks[item.index]
        let song = (choice ?? model.usual(item))?.song
        return HStack(spacing: 12) {
            Button { withAnimation(Motion.snappy) { model.toggle(item) } } label: {
                Image(systemName: choice == nil ? "circle" : "checkmark.circle.fill").font(.title3).foregroundStyle(choice == nil ? AnyShapeStyle(.tertiary) : AnyShapeStyle(.tint)).contentTransition(.symbolEffect(.replace))
            }
            .disabled(item.choices.isEmpty)
            .accessibilityLabel(Text("导入此歌曲") + Text(verbatim: "，\(song?.title ?? item.title)"))
            .accessibilityAddTraits(choice == nil ? [] : .isSelected)
            Button { if !item.choices.isEmpty { choosing = item } } label: {
                HStack(spacing: 12) {
                    CoverImage(reference: song?.coverUrl, size: 44, cornerRadius: 7)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(song?.title ?? item.title).lineLimit(1)
                        HStack(spacing: 5) {
                            if let song { Badge(song.platform == .netease ? String(localized: "网易云") : String(localized: "B 站")) }
                            Text(song?.artist ?? String(localized: "未找到匹配的音源")).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                        }
                        if song == nil || choice?.isDoubtful ?? true { Text("原文：\(item.original)").font(.caption).foregroundStyle(.tertiary).lineLimit(1) }
                    }
                    Spacer(minLength: 0)
                    if choice?.isDoubtful == true { Text("待确认").font(.caption.weight(.medium)).foregroundStyle(.orange) }
                    if !item.choices.isEmpty { Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary) }
                }
                .contentShape(.rect)
            }
        }
        .buttonStyle(.plain)
        .opacity(choice == nil && !item.choices.isEmpty ? 0.55 : 1)
    }

    private var bar: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                TextField("歌单名称", text: $model.name)
                    .disabled(model.saved != nil)
                    .submitLabel(.done)
                    .padding(.horizontal, 14)
                    .frame(height: 44)
                    .background(Color(.tertiarySystemFill), in: .capsule)
                Button { model.save() } label: {
                    HStack(spacing: 6) {
                        if let saved = model.saved { Text("\(saved) / \(model.picks.count)").monospacedDigit() } else { Text("导入 \(model.picks.count) 首") }
                    }
                    .fontWeight(.semibold)
                    .padding(.horizontal, 4)
                    .frame(height: 30)
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
                .disabled(model.picks.isEmpty || model.saved != nil || model.name.trimmed.isEmpty)
            }
            if let failure = model.failure {
                Text(failure).font(.footnote).foregroundStyle(.red)
            } else if model.saved != nil {
                Text("正在补充封面和歌名").font(.footnote).foregroundStyle(.secondary)
            } else if app.playlists.contains(where: { !$0.isSystem && $0.name.trimmed.caseInsensitiveCompare(model.name.trimmed) == .orderedSame }) {
                Text("已存在同名歌单，歌曲将添加到该歌单").font(.footnote).foregroundStyle(.secondary)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.bar)
    }
}

/// 一首歌的全部候选音源
private struct ChoiceSheet: View {
    let model: ImportModel
    let item: ImportItem
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(Array(item.choices.enumerated()), id: \.offset) { _, choice in
                        let isPicked = model.picks[item.index]?.song.key == choice.song.key
                        Button {
                            model.pick(choice, for: item)
                            dismiss()
                        } label: {
                            HStack(spacing: 12) {
                                CoverImage(reference: choice.song.coverUrl, size: 48, cornerRadius: 7)
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(choice.song.title).lineLimit(2)
                                    HStack(spacing: 5) {
                                        Badge(choice.song.platform == .netease ? String(localized: "网易云") : String(localized: "B 站"))
                                        Text(choice.song.artistLine).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                                    }
                                }
                                Spacer(minLength: 0)
                                Text(clock(choice.song.durationMs)).font(.footnote.monospacedDigit()).foregroundStyle(.secondary)
                                Image(systemName: "checkmark").foregroundStyle(.tint).opacity(isPicked ? 1 : 0)
                            }
                            .contentShape(.rect)
                        }
                        .buttonStyle(.plain)
                    }
                } header: { Text("原文：\(item.original)").textCase(nil) }
                Button("不导入此歌曲", role: .destructive) {
                    model.pick(nil, for: item)
                    dismiss()
                }
            }
            .navigationTitle("选择音源")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

private struct ImportDone: View {
    let model: ImportModel
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let added = Int(model.result?.added ?? 0), skipped = model.picks.count - added
        ContentUnavailableView {
            Label("导入完成", systemImage: "checkmark.circle")
        } description: {
            Text("已添加到歌单「\(model.name)」，共 \(added) 首")
            if skipped > 0 { Text("\(skipped) 首歌曲已在歌单中，未重复添加") }
        } actions: {
            Button("打开歌单") {
                let id = model.result?.playlistId ?? 0, name = model.name
                dismiss()
                router.open(.playlist(id: id, name: name))
            }
            .buttonStyle(.borderedProminent)
            Button("再导入一个") { model.restart() }.buttonStyle(.bordered)
        }
        .buttonBorderShape(.capsule)
        .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
        .haptic(.success, trigger: model.step)
    }
}
