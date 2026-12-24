import NeriCore
import SwiftUI

private enum ModDeedFilter: CaseIterable {
    case all, network, data, changes, screen, refused, called, switches

    var title: LocalizedStringResource {
        switch self {
        case .all: "全部"
        case .network: "联网"
        case .data: "读数据"
        case .changes: "改动"
        case .screen: "提示和弹窗"
        case .refused: "被拒绝"
        case .called: "应用叫它"
        case .switches: "开关和权限"
        }
    }

    func matches(_ deed: ModDeed) -> Bool {
        switch self {
        case .all: true
        case .network: deed.group == .network
        case .data: deed.group == .data
        case .changes: deed.group == .change
        case .screen: deed.group == .screen
        case .refused: deed.result == .refused
        case .called: deed.group == .called
        case .switches: deed.group == .app
        }
    }
}

/// 最上面的几个数字。网站后面的次数为 0 表示那是上次打开应用时的事
private struct ModDeedSummary {
    var sites: [(host: String, count: Int)] = []
    var changes = 0
    var refused = 0

    init(_ deeds: [ModDeed]) {
        var counts: [String: Int] = [:], order: [String] = []
        for deed in deeds {
            if let host = deed.subject, deed.isReached || deed.kind == .host {
                if counts[host] == nil { order.append(host) }
                counts[host, default: 0] += deed.kind == .host ? 0 : Int(deed.count)
            }
            if deed.group == .change, deed.result == .done { changes += Int(deed.count) }
            if deed.result == .refused { refused += Int(deed.count) }
        }
        let places = Dictionary(uniqueKeysWithValues: order.enumerated().map { ($1, $0) })
        sites = counts.map { ($0.key, $0.value) }.sorted { ($1.count, places[$0.host]!) < ($0.count, places[$1.host]!) }
    }
}

/// 一个模组做过的每一件事，按时间排，只有用户看得到。开着这一页时才整理，关掉就停
struct ModActivityPage: View {
    let mod: ModInfo
    @Environment(AppModel.self) private var app
    /// 空着表示还没读完
    @State private var deeds: [ModDeed]?
    @State private var summary = ModDeedSummary([])
    @State private var filter = ModDeedFilter.all
    @State private var query = ""
    @State private var openId: Int64?
    @State private var clears = false
    @State private var subscription: NeriCore.Subscription?

    var body: some View {
        let shown = (deeds ?? []).filter { filter.matches($0) && ModDeedText.matches($0, query) }
        List {
            if let deeds {
                Section {
                    tiles
                    if !summary.sites.isEmpty { sites }
                } footer: { Text("只保存在这台设备上，只留最近的一部分。内容、网址里的参数和登录信息从不记录") }
                    .listRowInsets(.init())
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                if !deeds.isEmpty { filters(deeds) }
                ForEach(days(shown), id: \.day) { day in
                    Section(day.title) {
                        ForEach(day.deeds) { deed in ModDeedRow(deed: deed, isOpen: openId == deed.id) { openId = openId == deed.id ? nil : deed.id } }
                    }
                }
            }
        }
        .overlay { if let deeds { emptiness(deeds, shown) } }
        .animation(Motion.gentle, value: filter)
        .navigationTitle("执行轨迹")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "搜索网站、歌单或歌名")
        .toolbar { if !shown.isEmpty { ToolbarItem(placement: .primaryAction) { more(shown) } } }
        .alert("清空执行轨迹？", isPresented: $clears) {
            Button("清空", role: .destructive) { app.perform { try await app.mods.core.activity.clear(id: mod.id) } }
            Button("取消", role: .cancel) {}
        } message: { Text("已经记下的都会删掉，不能恢复") }
        .onAppear {
            subscription = app.mods.core.activity.observe(id: mod.id) { latest in
                MainActor.assumeIsolated {
                    withAnimation(deeds == nil ? nil : Motion.gentle) { (deeds, summary) = (latest, ModDeedSummary(latest)) }
                }
            }
        }
        .onDisappear {
            subscription?.cancel()
            subscription = nil
        }
    }

    private func more(_ shown: [ModDeed]) -> some View {
        Menu("更多", systemImage: "ellipsis") {
            Button("复制", systemImage: "doc.on.doc") { copyText(ModDeedText.share(mod, shown), app: app) }
            ShareLink(item: ModDeedText.share(mod, shown)) { Label("分享", systemImage: "square.and.arrow.up") }
            Divider()
            Button("清空", systemImage: "trash", role: .destructive) { clears = true }
        }
    }

    // MARK: 总览

    /// 三个最要紧的数字，点一下就只看那一类，再点一下回到全部
    private var tiles: some View {
        HStack(spacing: 10) {
            tile(summary.sites.count, "网站", .network)
            tile(summary.changes, "改动", .changes)
            tile(summary.refused, "被拒绝", .refused, isAlarming: summary.refused > 0)
        }
    }

    private func tile(_ number: Int, _ title: LocalizedStringKey, _ wanted: ModDeedFilter, isAlarming: Bool = false) -> some View {
        let isChosen = filter == wanted
        return Button { toggle(wanted) } label: {
            VStack(alignment: .leading, spacing: 2) {
                Text(number, format: .number).font(.title2.weight(.semibold).monospacedDigit()).contentTransition(.numericText())
                    .foregroundStyle(isAlarming ? AnyShapeStyle(.red) : AnyShapeStyle(.primary))
                Text(title).font(.footnote).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .background(isChosen ? AnyShapeStyle(.tint.opacity(0.16)) : AnyShapeStyle(Color(.secondarySystemGroupedBackground)), in: .rect(cornerRadius: 20, style: .continuous))
            .contentShape(.rect)
        }
        .buttonStyle(.pressable(0.96))
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(isChosen ? [.isButton, .isSelected] : .isButton)
    }

    private var sites: some View {
        FlowLayout(spacing: 6) {
            ForEach(summary.sites.prefix(Self.shownSites), id: \.host) { site in
                ModTag(text: Text(verbatim: site.count == 0 ? site.host : "\(site.host)  \(site.count)"))
            }
            if summary.sites.count > Self.shownSites { ModTag(text: Text("还有 \(summary.sites.count - Self.shownSites) 个")) }
        }
        .padding(.top, 12)
    }

    /// 只列出有记录的几类
    private func filters(_ deeds: [ModDeed]) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(ModDeedFilter.allCases.filter { filter in deeds.contains(where: filter.matches) }, id: \.self) { wanted in
                    Chip(title: Text(wanted.title), isSelected: filter == wanted) { toggle(wanted) }
                }
            }
        }
        .scrollClipDisabled()
        .listRowInsets(.init())
        .listRowBackground(Color.clear)
    }

    private func toggle(_ wanted: ModDeedFilter) { filter = filter == wanted ? .all : wanted }

    // MARK: 列表

    private struct Day {
        let day: Date
        var deeds: [ModDeed]
        var title: String { ModDeedText.day(day) }
    }

    private func days(_ deeds: [ModDeed]) -> [Day] {
        var days: [Day] = []
        for deed in deeds {
            let day = Calendar.current.startOfDay(for: ModDeedText.date(deed.untilMs))
            if days.last?.day == day { days[days.count - 1].deeds.append(deed) } else { days.append(Day(day: day, deeds: [deed])) }
        }
        return days
    }

    @ViewBuilder
    private func emptiness(_ deeds: [ModDeed], _ shown: [ModDeed]) -> some View {
        if deeds.isEmpty {
            ContentUnavailableView("还没有记录", systemImage: "point.topleft.down.to.point.bottomright.curvepath", description: Text("用一用这个模组，它做的事会列在这里"))
                .allowsHitTesting(false)
        } else if shown.isEmpty {
            ContentUnavailableView("没有符合的记录", systemImage: "magnifyingglass").allowsHitTesting(false)
        }
    }

    private static let shownSites = 6
}

/// 一行一件事。点开看详情，再点收起
private struct ModDeedRow: View {
    let deed: ModDeed
    let isOpen: Bool
    let onToggle: () -> Void

    var body: some View {
        let isRefused = deed.result == .refused, problem = ModDeedText.problem(deed)
        Button(action: { withAnimation(Motion.gentle) { onToggle() } }) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(alignment: .top, spacing: 12) {
                    Image(systemName: ModDeedText.symbol(deed))
                        .foregroundStyle(isRefused ? AnyShapeStyle(.red) : AnyShapeStyle(.tint))
                        .frame(width: 26, height: 22)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(verbatim: ModDeedText.title(deed)).foregroundStyle(.primary).lineLimit(isOpen ? nil : 2)
                        if let problem { Text(verbatim: problem).font(.footnote).foregroundStyle(isRefused ? AnyShapeStyle(.red) : AnyShapeStyle(.primary)) }
                        Text(verbatim: ModDeedText.detail(deed)).font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                    VStack(alignment: .trailing, spacing: 4) {
                        if let result = ModDeedText.result(deed) { ModTag(text: Text(result), isWarning: isRefused) }
                        if deed.count > 1 { ModTag(text: Text("\(Int(deed.count)) 次")) }
                        if deed.isTrial { ModTag(text: Text("AI 试运行")) }
                    }
                    Image(systemName: "chevron.down").font(.caption.weight(.semibold)).foregroundStyle(.tertiary).rotationEffect(.degrees(isOpen ? 180 : 0)).padding(.top, 5)
                }
                if isOpen { details.padding(.leading, 38).transition(.opacity) }
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityHint(isOpen ? Text("收起详情") : Text("看详情"))
    }

    private var details: some View {
        Grid(alignment: .leadingFirstTextBaseline, horizontalSpacing: 14, verticalSpacing: 6) {
            ForEach(ModDeedText.fields(deed), id: \.value) { field in
                GridRow {
                    Text(field.label).foregroundStyle(.secondary)
                    Text(verbatim: field.value).monospaced(field.value == deed.name)
                }
            }
        }
        .font(.footnote)
    }
}

/// 不能点的小标签
struct ModTag: View {
    let text: Text
    var isWarning = false

    var body: some View {
        text
            .font(.caption)
            .monospacedDigit()
            .lineLimit(1)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .foregroundStyle(isWarning ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary))
            .background(isWarning ? AnyShapeStyle(.red.opacity(0.12)) : AnyShapeStyle(.fill.tertiary), in: .capsule)
    }
}
