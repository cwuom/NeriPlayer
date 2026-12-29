import NeriCore
import SwiftUI

/// 不喜欢名单：心动模式、私人漫游和切歌时都不放里面的
struct DislikesPage: View {
    enum Kind: CaseIterable { case all, songs, artists }
    enum Order: CaseIterable { case recent, oldest, nameUp, nameDown }

    @Environment(AppModel.self) private var app
    @State private var query = ""
    @State private var kind = Kind.all
    @State private var order = Order.recent
    @State private var editMode = EditMode.inactive
    @State private var selection: Set<String> = []
    @State private var editing: RuleRequest?
    @State private var removing: [String]?
    @State private var standard: DislikeRule?

    var body: some View {
        let shown = shown
        List(selection: $selection) {
            if query.isEmpty, editMode == .inactive { overview }
            Section {
                ForEach(shown, id: \.id) { item in
                    Button { editing = .items([item]) } label: { DislikeRow(item: item) }
                        .foregroundStyle(Color.primary)
                        .swipeActions { Button("移出", systemImage: "trash", role: .destructive) { remove([item.id]) } }
                        .disabled(editMode == .active)
                }
            } footer: { if !app.dislikes.isEmpty { Text("心动模式始终按名单跳过，私人漫游和歌单播放是否跳过由播放设置里的开关决定；失效的条目会在 2 天后自动移出。") } }
            // 上面有设置行时跟在它下面，字大或者屏幕矮也不会叠在一起
            if shown.isEmpty, query.isEmpty { empty.listRowBackground(Color.clear).listRowSeparator(.hidden) }
        }
        .environment(\.editMode, $editMode)
        .overlay { if shown.isEmpty, !query.isEmpty { ContentUnavailableView.search(text: query) } }
        .animation(Motion.gentle, value: shown.map(\.id))
        .searchable(text: $query, prompt: "搜索歌名或歌手")
        .navigationTitle(editMode == .active ? "已选 \(selection.count) 项" : "不喜欢名单")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { toolbar(shown) }
        .toolbar(editMode == .active ? .hidden : .automatic, for: .tabBar)
        .sheet(item: $editing) { DislikeRuleSheet(request: $0) { finishEditing() } }
        .alert("移出名单？", isPresented: .init(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { ids in
            Button("移出 \(ids.count) 项", role: .destructive) { remove(ids) }
            Button("取消", role: .cancel) {}
        } message: { _ in Text("移出后，这些歌可能会重新被推荐和播放。") }
        .task { await loadStandard() }
    }

    private var shown: [Dislike] {
        let words = query.trimmingCharacters(in: .whitespaces)
        let list = app.dislikes.filter { item in
            (kind == .all || item.isArtist == (kind == .artists)) &&
                (words.isEmpty || item.displayTitle.localizedStandardContains(words) || item.subtitle.localizedStandardContains(words))
        }
        return switch order {
        case .recent: list
        case .oldest: list.reversed()
        case .nameUp: list.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
        case .nameDown: list.sorted { $0.title.localizedStandardCompare($1.title) == .orderedDescending }
        }
    }

    @ViewBuilder
    private var overview: some View {
        Section {
            if !app.dislikes.isEmpty {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text(app.dislikes.count(where: \.isBlocking), format: .number).font(.largeTitle.weight(.semibold).monospacedDigit())
                    Text("项正在屏蔽").foregroundStyle(.secondary)
                }
            }
            if let standard {
                Button { editing = .standard(standard) } label: {
                    LabeledContent {
                        HStack(spacing: 4) {
                            Text(verbatim: standard.summary)
                            Image(systemName: "chevron.up.chevron.down").font(.caption2.weight(.semibold))
                        }
                        .foregroundStyle(.tint)
                    } label: {
                        Text("新标记的默认处理").foregroundStyle(Color.primary)
                        Text("只影响之后标记的歌曲和歌手").foregroundStyle(Color.secondary)
                    }
                    .contentShape(.rect)
                }
            }
        }
        if !app.dislikes.isEmpty {
            Picker("类型", selection: $kind) {
                Text("全部").tag(Kind.all)
                Text("歌曲").tag(Kind.songs)
                Text("歌手").tag(Kind.artists)
            }
            .pickerStyle(.segmented)
            .listRowBackground(Color.clear)
            .listRowInsets(.init())
        }
    }

    @ViewBuilder
    private var empty: some View {
        if app.dislikes.isEmpty {
            ContentUnavailableView("名单还是空的", systemImage: "hand.thumbsdown", description: Text("在歌曲的「更多」里点「不喜欢」，以后就会跳过这首歌或这位歌手。"))
        } else {
            ContentUnavailableView("没有符合条件的条目", systemImage: "line.3.horizontal.decrease")
        }
    }

    @ToolbarContentBuilder
    private func toolbar(_ shown: [Dislike]) -> some ToolbarContent {
        if editMode == .active {
            ToolbarItem(placement: .cancellationAction) {
                let all = Set(shown.map(\.id))
                Button(selection == all ? "全不选" : "全选") { selection = selection == all ? [] : all }
            }
            ToolbarItem(placement: .confirmationAction) { Button("完成") { finishEditing() } }
            ToolbarItemGroup(placement: .bottomBar) {
                Button("修改处理方式") { editing = .items(app.dislikes.filter { selection.contains($0.id) }) }.disabled(selection.isEmpty)
                Spacer()
                Button("移出名单", role: .destructive) { removing = Array(selection) }.disabled(selection.isEmpty)
            }
        } else if !app.dislikes.isEmpty {
            ToolbarItemGroup(placement: .primaryAction) {
                Menu("排序", systemImage: "arrow.up.arrow.down") {
                    Picker("排序", selection: $order) {
                        Text("最近标记").tag(Order.recent)
                        Text("最早标记").tag(Order.oldest)
                        Text("名称 A–Z").tag(Order.nameUp)
                        Text("名称 Z–A").tag(Order.nameDown)
                    }
                }
                Button("选择") { withAnimation(Motion.snappy) { editMode = .active } }
            }
        }
    }

    private func remove(_ ids: [String]) {
        app.perform {
            try await app.core.dislikes.remove(ids: ids)
            finishEditing()
        }
    }

    private func finishEditing() {
        withAnimation(Motion.snappy) { editMode = .inactive }
        selection = []
        Task { await loadStandard() }
    }

    private func loadStandard() async { standard = try? await app.core.dislikes.defaultRule() }
}

private struct DislikeRow: View {
    let item: Dislike

    var body: some View {
        HStack(spacing: 12) {
            CoverImage(reference: item.coverUrl, size: 44, cornerRadius: item.isArtist ? 22 : 7, symbol: item.isArtist ? "music.microphone" : "music.note")
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: item.displayTitle).lineLimit(1)
                Text(item.isArtist ? String(localized: "歌手 · 屏蔽全部作品") : item.subtitle).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer(minLength: 0)
            Text(verbatim: item.badge).font(.footnote.monospacedDigit()).foregroundStyle(item.isBlocking ? .secondary : .tertiary)
        }
        .contentShape(.rect)
    }
}

/// 要改哪些条目的规则；没有条目时改的是默认规则
struct RuleRequest: Identifiable {
    let id = UUID()
    let items: [Dislike]
    let rule: DislikeRule
    let isStandard: Bool

    static func items(_ items: [Dislike]) -> RuleRequest {
        RuleRequest(items: items, rule: items.first?.rule ?? DislikeRule(isPermanent: true, skips: 0, days: 0), isStandard: false)
    }

    static func standard(_ rule: DislikeRule) -> RuleRequest { RuleRequest(items: [], rule: rule, isStandard: true) }
}

struct DislikeRuleSheet: View {
    let request: RuleRequest
    let done: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var isPermanent = true
    @State private var usesSkips = true
    @State private var usesDays = false
    @State private var skips = 3
    @State private var days = 7

    var body: some View {
        NavigationStack {
            Form {
                if request.items.count == 1, let item = request.items.first { status(item) }
                Section {
                    Picker("处理方式", selection: $isPermanent) {
                        Text("永久屏蔽").tag(true)
                        Text("暂时屏蔽").tag(false)
                    }
                    .pickerStyle(.segmented)
                    if !isPermanent {
                        // 两项至少留一项，否则等于没有屏蔽
                        Toggle("按次数恢复", isOn: .init(get: { usesSkips }, set: { usesSkips = $0; if !$0 { usesDays = true } }))
                        if usesSkips { Stepper(value: $skips, in: 1...10) { Text("跳过 \(skips) 次后恢复").monospacedDigit() } }
                        Toggle("按天数恢复", isOn: .init(get: { usesDays }, set: { usesDays = $0; if !$0 { usesSkips = true } }))
                        if usesDays { Stepper(value: $days, in: 1...90) { Text("\(days) 天后恢复").monospacedDigit() } }
                    }
                } header: { Text("处理方式") } footer: { footer }
            }
            .animation(Motion.snappy, value: [isPermanent, usesSkips, usesDays])
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("保存") { save() } }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear {
            isPermanent = request.rule.isPermanent
            guard !isPermanent else { return }
            usesSkips = request.rule.skips > 0
            usesDays = request.rule.days > 0
            if usesSkips { skips = Int(request.rule.skips) }
            if usesDays { days = Int(request.rule.days) }
        }
    }

    private var title: String {
        if request.isStandard { return String(localized: "新标记的默认处理") }
        return request.items.count == 1 ? request.items[0].displayTitle : String(localized: "修改 \(request.items.count) 项")
    }

    private func status(_ item: Dislike) -> some View {
        Section {
            VStack(alignment: .leading, spacing: 6) {
                Group {
                    if item.rule.isPermanent {
                        Text("永久屏蔽中")
                    } else if !item.isBlocking {
                        Text("已失效")
                    } else if item.rule.skips > 0 {
                        Text("已跳过 \(item.skipped) / \(item.rule.skips) 次")
                    } else {
                        Text(verbatim: item.badge)
                    }
                }
                .font(.headline)
                Group {
                    if item.rule.isPermanent {
                        Text("移出名单之前一直跳过。")
                    } else if item.isBlocking, item.blockedUntilMs > 0 {
                        Text("\(Date(milliseconds: item.blockedUntilMs).formatted(date: .abbreviated, time: .omitted)) 后不再跳过")
                    } else if !item.isBlocking {
                        Text("下次轮到时会照常播放。")
                    }
                    Text("标记于 \(Date(milliseconds: item.markedAtMs).formatted(date: .abbreviated, time: .shortened))")
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
            }
            .padding(.vertical, 2)
        }
    }

    @ViewBuilder
    private var footer: some View {
        VStack(alignment: .leading, spacing: 4) {
            if !isPermanent, usesSkips, usesDays { Text("两项都开启时，任意一项到期就不再跳过。") }
            if request.isStandard { Text("只影响之后标记的歌曲和歌手，已有条目保持不变。") } else { Text("保存后，已跳过的次数会重新计算。") }
        }
    }

    private func save() {
        let rule = DislikeRule(isPermanent: isPermanent, skips: !isPermanent && usesSkips ? Int32(skips) : 0, days: !isPermanent && usesDays ? Int32(days) : 0)
        app.perform {
            if request.isStandard {
                try await app.core.dislikes.setDefaultRule(rule: rule)
            } else {
                try await app.core.dislikes.apply(rule: rule, ids: request.items.map(\.id))
            }
            done()
            dismiss()
        }
    }
}

extension Date {
    nonisolated init(milliseconds: Int64) { self.init(timeIntervalSince1970: Double(milliseconds) / 1000) }
}

private extension DislikeRule {
    var summary: String {
        if isPermanent { return String(localized: "永久屏蔽") }
        return [skips > 0 ? String(localized: "\(Int(skips)) 次") : nil, days > 0 ? String(localized: "\(Int(days)) 天") : nil].compactMap { $0 }.joined(separator: " · ")
    }
}

private extension Dislike {
    /// 别的设备同步来的旧条目可能没带名字
    var displayTitle: String {
        guard title.isEmpty else { return title }
        let tail = key.split(separator: ":").last.map(String.init) ?? key
        return isArtist ? String(localized: "歌手 \(tail)") : String(localized: "歌曲 \(tail)")
    }

    var badge: String {
        if rule.isPermanent { return String(localized: "永久") }
        guard isBlocking else { return String(localized: "已失效") }
        var parts: [String] = []
        if rule.skips > 0 { parts.append(String(localized: "\(skipped)/\(rule.skips) 次")) }
        if blockedUntilMs > 0 {
            let left = Date(milliseconds: blockedUntilMs).timeIntervalSinceNow
            parts.append(String(localized: "剩 \(max(1, Int((left / 86_400).rounded(.up)))) 天"))
        }
        return parts.joined(separator: " · ")
    }
}
