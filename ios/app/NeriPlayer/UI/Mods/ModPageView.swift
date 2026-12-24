import NeriCore
import Observation
import SwiftUI

extension ModPageLink: @retroactive @unchecked Sendable {}
extension ModPageLook: @retroactive @unchecked Sendable {}
extension ModPageSession: @retroactive @unchecked Sendable {}
extension ModPart: @retroactive @unchecked Sendable {}

extension ModPassage: @retroactive @unchecked Sendable {}
extension ModSpan: @retroactive @unchecked Sendable {}

/// 一块内容和它跟上下两块的关系。相邻的列表和控件连成一张卡片，之间没有空隙
struct ModPageSlot: Identifiable {
    let part: ModPart
    let gap: CGFloat
    let joinsPrevious: Bool
    let joinsNext: Bool
    var id: String { part.key }

    /// 装在别的内容块里时，块和块隔多少由外面那一块决定
    static func arrange(_ given: [ModPart], isInside: Bool = false) -> [ModPageSlot] {
        let parts = given.flatMap(unfolded)
        return parts.enumerated().map { index, part in
            let previous = index > 0 ? parts[index - 1] : nil
            let joins = isPanel(part) && previous.map(isPanel) == true
            return ModPageSlot(
                part: part, gap: joins || isInside ? 0 : gap(previous, part), joinsPrevious: joins,
                joinsNext: isPanel(part) && index + 1 < parts.count && isPanel(parts[index + 1])
            )
        }
    }

    /// 正看着的那一页的内容接在标签后面，和直接写在页面上一样
    private static func unfolded(_ part: ModPart) -> [ModPart] { [part] + ((part as? ModPart.Pager)?.parts.flatMap(unfolded) ?? []) }

    /// 相连的几块归成一组
    static func joined(_ slots: [ModPageSlot]) -> [[ModPageSlot]] {
        slots.reduce(into: []) { groups, slot in if slot.joinsPrevious, !groups.isEmpty { groups[groups.count - 1].append(slot) } else { groups.append([slot]) } }
    }

    /// 放进卡片里的几种。空的列表不画卡片
    private static func isPanel(_ part: ModPart) -> Bool {
        switch part {
        case let part as ModPart.Rows: !part.items.isEmpty
        case let part as ModPart.Input: part.kind != .search
        case is ModPart.Toggle, is ModPart.Select, is ModPart.Slider, is ModPart.Progress, is ModPart.Bars, is ModPart.Chart: true
        default: false
        }
    }

    private static func gap(_ previous: ModPart?, _ part: ModPart) -> CGFloat {
        guard let previous else { return 4 }
        if part is ModPart.Space || previous is ModPart.Space { return 0 }
        if part is ModPart.Heading { return 28 }
        if previous is ModPart.Heading { return 10 }
        return part is ModPart.Divider || previous is ModPart.Divider ? 16 : 14
    }
}

/// 从一块会停在顶上的内容开始，到下一块这样的为止
struct ModPageSection: Identifiable {
    let header: ModPageSlot?
    var slots: [ModPageSlot]
    var id: String { header?.id ?? "" }

    static func split(_ slots: [ModPageSlot]) -> [ModPageSection] {
        slots.reduce(into: [ModPageSection(header: nil, slots: [])]) { sections, slot in
            if slot.part.isSticky { sections.append(.init(header: slot, slots: [])) } else { sections[sections.count - 1].slots.append(slot) }
        }
    }
}

/// 一个打开着的模组页面。界面收起以后跟着关掉，脚本那边也就停了
@Observable
final class ModPageModel {
    @ObservationIgnored let session: ModPageSession
    @ObservationIgnored private var subscription: NeriCore.Subscription?
    private(set) var look: ModPageLook?
    private(set) var sections: [ModPageSection] = []

    init(_ link: ModPageLink, use: ModPageUse, mods: Mods) {
        session = mods.places.session(link: link, use: use)
        subscription = session.observe { [weak self] look in MainActor.assumeIsolated { self?.changed(look) } }
    }

    private func changed(_ next: ModPageLook) {
        let isFirst = look?.isReady != true
        withAnimation(isFirst ? Motion.gentle : Motion.snappy) {
            sections = ModPageSection.split(ModPageSlot.arrange(next.parts))
            look = next
        }
    }

    nonisolated deinit {
        let session = session
        Task { @MainActor in session.close() }
    }
}

/// 打开着的那一页。换到别的页面时重新开一个，正在输入的文字这些不会带过去
struct ModPageHolder<Content: View>: View {
    let link: ModPageLink
    var use = ModPageUse.page
    @ViewBuilder let content: (ModPageModel) -> Content
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.pageInset) private var inset
    @State private var model: ModPageModel?
    @State private var isVisible = false

    var body: some View {
        Group { if let model { content(model).environment(\.pageInset, model.look?.inset.map { CGFloat($0.doubleValue) } ?? inset) } else { Color.clear.frame(height: use == .card ? 0 : nil) } }
            .onAppear {
                if model == nil { model = ModPageModel(link, use: use, mods: app.mods.core) }
                isVisible = true
                tell()
            }
            .onDisappear { isVisible = false; tell() }
            .onChange(of: scenePhase) { tell() }
    }

    /// 切到别的标签或者退到后台时，脚本停下定时的更新
    private func tell() { model?.session.setShown(isShown: isVisible && scenePhase != .background) }
}

/// 单独打开的一页
struct ModPageScreen: View {
    let link: ModPageLink
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ModPageHolder(link: link) { model in
            ScrollView { ModPageContent(model: model).padding(.bottom, 24) }
                .scrollDismissesKeyboard(.interactively)
                .refreshable { try? await model.session.refresh() }
                .navigationTitle(Text(verbatim: model.look?.title ?? ""))
                .toolbar { ModPageActions(model: model, most: 3) }
                .onChange(of: model.look?.isFinished) { _, isFinished in if isFinished == true { dismiss() } }
        }
        .toolbarTitleDisplayMode(.inline)
    }
}

/// 媒体库或者探索里当标签用的一页，外面已经有能滚动的容器
struct ModPageTab: View {
    let link: ModPageLink
    /// 不为空时，这一页代替的是音源自己的那一页
    var source: ModSource?
    var create: (() -> Void)?
    @Environment(AppModel.self) private var app

    var body: some View {
        ModPageHolder(link: link) { model in
            VStack(spacing: 12) {
                ModTabActions(model: model, create: create)
                ModPageContent(model: model)
            }
            // 在应用里改了这个平台的歌单，或者登录过期后又续好了，都要重新取
            .onChange(of: app.mods.playlistRevision) { if source != nil { model.session.renew() } }
            .onChange(of: source?.login) { old, _ in if old == .expired { model.session.renew() } }
        }
        .id(link.id)
    }
}

/// 标签没有自己的标题栏，它的动作和刷新排成一行
private struct ModTabActions: View {
    let model: ModPageModel
    let create: (() -> Void)?
    @Environment(\.pageInset) private var inset
    @State private var isRefreshing = false

    var body: some View {
        let actions = (model.look?.actions ?? []).filter { $0.press != nil }
        ScrollView(.horizontal) {
            HStack(spacing: 10) {
                if let create {
                    Button(action: create) { Label("新建歌单", systemImage: "plus").font(.subheadline.weight(.semibold)).frame(height: 21).padding(.vertical, 3) }.buttonStyle(.bordered).buttonBorderShape(.capsule)
                }
                ForEach(Array(actions.enumerated()), id: \.offset) { _, key in ModKeyButton(key: key, model: model) }
                Button {
                    isRefreshing = true
                    Task {
                        try? await model.session.refresh()
                        isRefreshing = false
                    }
                } label: {
                    Label("刷新", systemImage: "arrow.clockwise").labelStyle(.iconOnly).font(.subheadline.weight(.semibold)).frame(width: 20, height: 21).padding(.vertical, 3)
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.capsule)
                .disabled(isRefreshing)
            }
        }
        .contentMargins(.horizontal, inset, for: .scrollContent)
        .scrollIndicators(.hidden)
        .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
    }
}

/// 页面自己的动作放在标题栏，放不下的收进菜单
struct ModPageActions: ToolbarContent {
    let model: ModPageModel
    let most: Int

    var body: some ToolbarContent {
        let actions = (model.look?.actions ?? []).filter { $0.press != nil }
        let shown = actions.count > most ? most - 1 : actions.count
        ToolbarItemGroup(placement: .topBarTrailing) {
            ForEach(Array(actions.prefix(shown).enumerated()), id: \.offset) { _, key in button(key) }
            if actions.count > shown {
                Menu("更多操作", systemImage: "ellipsis") { ForEach(Array(actions.dropFirst(shown).enumerated()), id: \.offset) { _, key in button(key) } }
            }
        }
    }

    private func button(_ key: ModPageKey) -> some View {
        Button(role: key.style == .danger ? .destructive : nil) { if let press = key.press { model.session.act(press: press) } } label: {
            if let art = ModArt(key.shapes) { Label { Text(verbatim: key.title) } icon: { Image(uiImage: art.image(size: 24)) } } else { Text(verbatim: key.title) }
        }
        .disabled(!key.isEnabled)
    }
}

/// 一页的内容。内容由脚本决定，样子由应用来画
struct ModPageContent: View {
    let model: ModPageModel
    @Environment(\.pageSurface) private var surface
    @Environment(\.pageInset) private var inset
    @State private var width: CGFloat = 0

    var body: some View {
        Group {
            if let look = model.look {
                if look.isGone {
                    ContentUnavailableView {
                        Image(systemName: "puzzlepiece.extension").font(.system(size: 44)).foregroundStyle(.secondary)
                    } description: {
                        Text("这一页已经关掉了。模组可能停用了，或者不再允许它添加页面")
                    }
                    .padding(.top, 60)
                } else if look.isReady {
                    parts(look)
                } else if let trouble = look.trouble {
                    ContentUnavailableView {
                        Label("这一页没能打开", systemImage: "exclamationmark.triangle")
                    } description: {
                        Text(verbatim: trouble.words)
                    } actions: {
                        Button("重试") { model.session.retry() }.buttonStyle(.bordered).buttonBorderShape(.capsule)
                    }
                    .padding(.top, 60)
                } else {
                    PatientSpinner().frame(maxWidth: .infinity).padding(.top, 120)
                }
            }
        }
        .transition(.opacity)
        .frame(maxWidth: 840)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .frame(maxWidth: .infinity)
    }

    private func parts(_ look: ModPageLook) -> some View {
        LazyVStack(alignment: .leading, spacing: 0, pinnedViews: .sectionHeaders) {
            if let trouble = look.trouble {
                HStack(alignment: .firstTextBaseline, spacing: 10) {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange)
                    Text(verbatim: trouble.words).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
                    Button("关闭", systemImage: "xmark") { model.session.dismissTrouble() }.labelStyle(.iconOnly).font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
                }
                .padding(14)
                .background(.orange.opacity(0.12), in: .rect(cornerRadius: 16, style: .continuous))
                .padding(.horizontal, inset)
                .padding(.vertical, 8)
            }
            ForEach(model.sections) { section in
                Section {
                    ForEach(section.slots) { ModPartView(slot: $0, model: model, look: look, width: width) }
                } header: {
                    if let header = section.header {
                        ModPartView(slot: header, model: model, look: look, width: width).padding(.bottom, 6).frame(maxWidth: .infinity, alignment: .leading).background(surface)
                    }
                }
            }
        }
    }
}

extension ModTrouble {
    var words: String { known.map { String(localized: $0) } ?? detail }
}

/// 很快就有结果时不必闪一下
struct PatientSpinner: View {
    var size = ControlSize.regular
    @State private var isShown = false

    var body: some View {
        ProgressView().controlSize(size).opacity(isShown ? 1 : 0).task {
            try? await Task.sleep(for: .milliseconds(300))
            isShown = !Task.isCancelled
        }
    }
}
