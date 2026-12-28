import NeriCore
import Observation
import SwiftUI

extension ModWork: @retroactive @unchecked Sendable {}

/// 一个弹窗里现在选了什么。填的内容记在 `question` 里，这里只为了让界面跟着变
@Observable
final class ModDialogState {
    enum Row: Identifiable {
        case heading(id: String, title: String)
        case field(ModField, isFirst: Bool, isLast: Bool)
        case group(ModPick, shown: [Int])
        /// `pick` 为空时点一下就算回答
        case option(ModPick?, ModChoice, isFirst: Bool, isLast: Bool)

        var id: String {
            switch self {
            case .heading(let id, _): "heading \(id)"
            case .field(let field, _, _): "field \(field.key)"
            case .group(let pick, _): "group \(pick.key)"
            case .option(let pick, let choice, _, _): "option \(pick?.key ?? "") \(choice.index)"
            }
        }
    }

    @ObservationIgnored let question: ModQuestion
    private(set) var picked: [String: Set<Int>] = [:]
    private(set) var isComplete: Bool
    var query = ""

    init(_ question: ModQuestion) {
        self.question = question
        isComplete = question.isComplete
        for part in question.parts { if let key = part.pick?.key { picked[key] = Set(question.picked(key: key).map(\.intValue)) } }
    }

    /// 除了问的那句话还有没有别的
    var isPlain: Bool { question.choices.isEmpty && question.parts.isEmpty && question.page == nil }

    func isPicked(_ pick: ModPick, _ index: Int) -> Bool { picked[pick.key]?.contains(index) == true }
    func canPick(_ pick: ModPick, _ index: Int) -> Bool { !pick.isMultiple || isPicked(pick, index) || (picked[pick.key]?.count ?? 0) < Int(pick.max) }

    func toggle(_ pick: ModPick, _ index: Int) {
        question.toggle(key: pick.key, index: Int32(index))
        refresh(pick)
    }

    /// 搜索时只动看得到的那些
    func pickAll(_ pick: ModPick, _ shown: [Int], _ wanted: Bool) {
        question.pickAll(key: pick.key, indexes: shown.map { KotlinInt(int: Int32($0)) }, wanted: wanted)
        refresh(pick)
    }

    private func refresh(_ pick: ModPick) {
        picked[pick.key] = Set(question.picked(key: pick.key).map(\.intValue))
        isComplete = question.isComplete
    }

    /// 搜索时只留下对得上的选项
    var rows: [Row] {
        let wanted = query.trimmed
        if !question.choices.isEmpty { return options(nil, question.choices, wanted).rows }
        let parts = question.parts
        return parts.enumerated().flatMap { index, part -> [Row] in
            if let pick = part.pick {
                let found = options(pick, pick.choices, wanted)
                return found.rows.isEmpty ? [] : [.group(pick, shown: found.shown)] + found.rows
            }
            guard wanted.isEmpty else { return [] }
            if let field = part.field {
                return [.field(field, isFirst: index == 0 || parts[index - 1].field == nil, isLast: index == parts.count - 1 || parts[index + 1].field == nil)]
            }
            return part.heading.map { [.heading(id: "\(index)", title: $0)] } ?? []
        }
    }

    private func options(_ pick: ModPick?, _ all: [ModChoice], _ wanted: String) -> (rows: [Row], shown: [Int]) {
        var rows: [Row] = [], shown: [Int] = [], start = 0
        while start < all.count {
            let heading = all[start].isHeading ? all[start] : nil, body = heading == nil ? start : start + 1
            let end = all[body...].firstIndex(where: \.isHeading) ?? all.count
            let found = all[body..<end].filter { wanted.isEmpty || $0.title.localizedCaseInsensitiveContains(wanted) || $0.detail.localizedCaseInsensitiveContains(wanted) }
            if let heading, !found.isEmpty || wanted.isEmpty { rows.append(.heading(id: "\(pick?.key ?? "") \(start)", title: heading.title)) }
            for (position, choice) in found.enumerated() {
                rows.append(.option(pick, choice, isFirst: position == 0, isLast: position == found.count - 1))
                shown.append(Int(choice.index))
            }
            start = max(end, start + 1)
        }
        return (rows, shown)
    }
}

/// 这个弹窗是哪个模组弹的。由应用写上，模组改不掉也去不掉。`shown` 已经是模组自己的图标时，这里不再画一遍
private struct ModByline: View {
    let modName: String
    let owner: ModLook?
    let shown: ModBadge?

    var body: some View {
        HStack(spacing: 6) {
            if let owner, shown?.isOwn != true { ModTile(look: owner, size: 18) }
            Text("来自模组「\(modName)」").font(.footnote).foregroundStyle(.secondary).lineLimit(1)
        }
    }
}

/// 标题旁边的图标，跟着主按钮用警示色
private struct ModBadgeTile: View {
    let badge: ModBadge
    let owner: ModLook?
    var isDangerous = false
    var size: CGFloat = 52

    var body: some View {
        if badge.isOwn {
            if let owner { ModTile(look: owner, size: size) }
        } else if let art = ModArt(badge.shapes) {
            let color = isDangerous ? AnyShapeStyle(.red) : AnyShapeStyle(.tint)
            ModGlyph(art: art, size: size * 0.54).foregroundStyle(color).frame(width: size, height: size)
                .background(color.opacity(0.14), in: .rect(cornerRadius: size * 0.3, style: .continuous))
        }
    }
}

private struct ModDialogPicture: View {
    let picture: NeriCore.ModPicture
    /// 横幅铺满这么宽，方形的固定大小
    let width: CGFloat
    var side: CGFloat = 132

    var body: some View {
        let size = picture.isWide ? CGSize(width: width, height: width * 9 / 16) : CGSize(width: side, height: side)
        WebPicture(reference: picture.url, size: size, cornerRadius: picture.isWide ? 18 : side * 0.14, symbol: "photo")
            .frame(maxWidth: picture.isWide || side < 100 ? nil : .infinity)
            .accessibilityHidden(picture.detail.isEmpty)
            .accessibilityLabel(Text(verbatim: picture.detail))
    }
}

/// 说明、图片和所有的行。几百行也只画看得到的那几行
private struct ModDialogRows: View {
    @Bindable var state: ModDialogState
    let width: CGFloat
    var showsPicture = true
    var isCentered = false

    var body: some View {
        let question = state.question, rows = state.rows, isSearching = !state.query.trimmed.isEmpty
        LazyVStack(alignment: .leading, spacing: 0) {
            if !isSearching {
                if showsPicture, let picture = question.picture { ModDialogPicture(picture: picture, width: width).padding(.bottom, 14) }
                if !question.message.isEmpty {
                    Text(verbatim: question.message).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(isCentered ? .center : .leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: isCentered ? .center : .leading).padding(.bottom, state.isPlain ? 0 : 14)
                }
            }
            if let page = question.page { ModDialogPage(question: question, link: page) }
            ForEach(rows) { row($0) }
            if rows.isEmpty, isSearching { Text("无搜索结果").font(.subheadline).foregroundStyle(.secondary).frame(maxWidth: .infinity).padding(.vertical, 28) }
        }
    }

    @ViewBuilder
    private func row(_ row: ModDialogState.Row) -> some View {
        let question = state.question
        switch row {
        case .heading(_, let title):
            Text(verbatim: title).font(.footnote.weight(.semibold)).foregroundStyle(.secondary).padding(.horizontal, 14).padding(.top, 14).padding(.bottom, 7).accessibilityAddTraits(.isHeader)
        case .field(let field, let isFirst, let isLast):
            ModFieldRow(field: field, isLive: true) {
                question.setText(key: field.key, value: $0)
            } onSwitch: {
                question.setSwitch(key: field.key, isOn: $0)
            } onNumber: { question.setNumber(key: field.key, value: $0) }
                .modifier(ModDialogCell(isFirst: isFirst, isLast: isLast))
        case .group(let pick, let shown): group(pick, shown)
        case .option(let pick, let choice, let isFirst, let isLast): option(pick, choice).modifier(ModDialogCell(isFirst: isFirst, isLast: isLast))
        }
    }

    private func group(_ pick: ModPick, _ shown: [Int]) -> some View {
        let count = state.picked[pick.key]?.count ?? 0
        return HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: pick.title).font(.subheadline.weight(.semibold)).accessibilityAddTraits(.isHeader)
                if !pick.detail.isEmpty { Text(verbatim: pick.detail).font(.footnote).foregroundStyle(.secondary) }
                if pick.isMultiple {
                    Group {
                        if count < Int(pick.min) {
                            Text("至少选 \(Int(pick.min)) 项")
                        } else if pick.max < pick.size {
                            Text("已选 \(count) 项，最多 \(Int(pick.max)) 项")
                        } else {
                            Text("已选 \(count) 项")
                        }
                    }
                    .font(.footnote.monospacedDigit()).foregroundStyle(count < Int(pick.min) ? AnyShapeStyle(.orange) : AnyShapeStyle(.secondary)).contentTransition(.numericText())
                }
            }
            Spacer(minLength: 0)
            // 有数量上限时全选没有意义
            if pick.isMultiple, pick.max >= pick.size, shown.count > 1 {
                let isAll = shown.allSatisfy { state.isPicked(pick, $0) }
                Button(isAll ? "取消全选" : "全选") { withAnimation(Motion.snappy) { state.pickAll(pick, shown, !isAll) } }.font(.subheadline)
            }
        }
        .padding(.horizontal, 14)
        .padding(.top, 14)
        .padding(.bottom, 8)
    }

    private func option(_ pick: ModPick?, _ choice: ModChoice) -> some View {
        let index = Int(choice.index), isPicked = pick.map { state.isPicked($0, index) } ?? false, isEnabled = pick.map { state.canPick($0, index) } ?? true
        return Button {
            if let pick { withAnimation(Motion.snappy) { state.toggle(pick, index) } } else { state.question.pick(index: choice.index) }
        } label: {
            HStack(spacing: 12) {
                if let art = ModArt(choice.shapes) { ModGlyph(art: art, size: 22) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: choice.title).lineLimit(3)
                    if !choice.detail.isEmpty { Text(verbatim: choice.detail).font(.footnote).foregroundStyle(.secondary).lineLimit(2) }
                }
                .multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                if let pick {
                    Image(systemName: isPicked ? "checkmark.circle.fill" : pick.isMultiple ? "circle" : "").font(.title3)
                        .foregroundStyle(isPicked ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary)).contentTransition(.symbolEffect(.replace))
                }
            }
            .contentShape(.rect)
        }
        .buttonStyle(.pressable(0.98))
        .disabled(!isEnabled)
        .opacity(isEnabled ? 1 : 0.4)
        .haptic(.selection, trigger: isPicked)
        .accessibilityAddTraits(isPicked ? .isSelected : [])
    }
}

/// 弹窗中间画的是模组自己的一页，里面填的内容跟着按钮一起交给脚本
private struct ModDialogPage: View {
    let question: ModQuestion
    let link: ModPageLink

    var body: some View {
        ModPageHolder(link: link, use: .dialog) { model in
            ModPageContent(model: model)
                .onAppear { question.session = model.session }
                .onChange(of: model.look?.isFinished) { _, isFinished in if isFinished == true { question.finish() } }
        }
        .environment(\.pageInset, 0)
        .environment(\.pageSurface, .dialogSurface)
    }
}

/// 连在一起的几行合成一张卡片
private struct ModDialogCell: ViewModifier {
    let isFirst: Bool
    let isLast: Bool

    func body(content: Content) -> some View {
        let top: CGFloat = isFirst ? 16 : 0, bottom: CGFloat = isLast ? 16 : 0
        content
            .padding(.horizontal, 14)
            .padding(.vertical, 11)
            .frame(maxWidth: .infinity, minHeight: 50, alignment: .leading)
            .overlay(alignment: .bottom) { if !isLast { Divider().padding(.leading, 14) } }
            .background(.fill.quaternary, in: .rect(cornerRadii: .init(topLeading: top, bottomLeading: bottom, bottomTrailing: bottom, topTrailing: top), style: .continuous))
    }
}

/// 主按钮在右边。一共三个时它单独占一整行
private struct ModDialogButtons: View {
    let state: ModDialogState
    @Environment(AppModel.self) private var app

    var body: some View {
        let question = state.question, second = question.answers.dropFirst().first
        Group {
            if !question.needsButton {
                cancel.lineLimit(2)
            } else if let second {
                VStack(spacing: 10) {
                    main.lineLimit(2)
                    ModButtonPair {
                        cancel
                        Button { question.press(index: 1) } label: { label(Text(verbatim: second.title)) }.buttonStyle(.bordered).tint(second.isDangerous ? .red : app.accentColor).disabled(!state.isComplete)
                    }
                }
            } else {
                ModButtonPair {
                    cancel
                    main
                }
            }
        }
        .buttonBorderShape(.capsule)
    }

    private var cancel: some View {
        Button { state.question.dismiss() } label: { label(state.question.cancelLabel.isEmpty ? Text("取消") : Text(verbatim: state.question.cancelLabel)).foregroundStyle(Color.primary) }.buttonStyle(.bordered).tint(.gray)
    }

    /// 还没选够时点不了
    private var main: some View {
        let own = state.question.answers.first, title = own?.title ?? state.question.confirmLabel
        return Button { state.question.confirm() } label: { label(title.isEmpty ? Text("确定") : Text(verbatim: title)).fontWeight(.semibold) }
            .buttonStyle(.borderedProminent)
            .tint(own?.isDangerous == true ? .red : app.accentColor)
            .disabled(!state.isComplete)
    }

    private func label(_ text: Text) -> some View { text.minimumScaleFactor(0.7).multilineTextAlignment(.center).frame(maxWidth: .infinity).padding(.vertical, 6) }
}

/// 取消在左边，另一个在右边，两个一样宽。名字长或者字大、缩小了也放不下时改成上下排
private struct ModButtonPair<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        ViewThatFits(in: .horizontal) {
            ModEvenRow(gap: 12) { content }.lineLimit(1)
            // 上下排时取消在最下面
            ModStackUp(gap: 10) { content }.lineLimit(2)
        }
    }
}

/// 一样宽的一排。说自己最少要多宽时，按字缩到七成多来算
nonisolated struct ModEvenRow: Layout {
    let gap: CGFloat

    private func side(_ width: CGFloat, _ count: Int) -> CGFloat { max(0, (width - gap * CGFloat(count - 1)) / CGFloat(max(1, count))) }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        let widest = subviews.map { $0.sizeThatFits(.unspecified).width }.max() ?? 0
        let width = proposal.width ?? widest * 0.76 * CGFloat(subviews.count) + gap * CGFloat(max(0, subviews.count - 1))
        return CGSize(width: width, height: subviews.map { $0.sizeThatFits(.init(width: side(width, subviews.count), height: nil)).height }.max() ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        let side = side(bounds.width, subviews.count)
        for (index, child) in subviews.enumerated() {
            child.place(at: CGPoint(x: bounds.minX + CGFloat(index) * (side + gap), y: bounds.midY), anchor: .leading, proposal: .init(width: side, height: nil))
        }
    }
}

/// 从下往上排，第一个在最底下
nonisolated private struct ModStackUp: Layout {
    let gap: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        let sizes = subviews.map { $0.sizeThatFits(.init(width: proposal.width, height: nil)) }
        return CGSize(width: proposal.width ?? sizes.map(\.width).max() ?? 0, height: sizes.map(\.height).reduce(0, +) + gap * CGFloat(max(0, sizes.count - 1)))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        var bottom = bounds.maxY
        for child in subviews {
            let given = ProposedViewSize(width: bounds.width, height: nil)
            child.place(at: CGPoint(x: bounds.minX, y: bottom), anchor: .bottomLeading, proposal: given)
            bottom -= child.sizeThatFits(given).height + gap
        }
    }
}

/// 从底部升起的样子。标题和按钮固定，中间滚动
struct ModDialogSheet: View {
    @State private var state: ModDialogState
    @State private var heights = (top: CGFloat(90), middle: CGFloat(200), bottom: CGFloat(80))
    @State private var width: CGFloat = 340
    /// 面板现在有多高，键盘挡住的不算
    @State private var room: CGFloat = 0

    init(question: ModQuestion) { _state = State(initialValue: ModDialogState(question)) }

    var body: some View {
        // 横屏又弹着键盘时，标题跟着内容一起滚，给要选的那几行让地方
        let isTight = room > 0 && room - heights.top - heights.bottom < min(110, heights.middle - 12)
        ScrollView {
            if isTight {
                // 搜的时候先看得到结果，但还是要写明是哪个模组在问
                Group {
                    if state.query.trimmed.isEmpty { title } else { ModByline(modName: state.question.modName, owner: state.question.owner, shown: nil).frame(maxWidth: .infinity, alignment: .leading) }
                }
                .padding(.horizontal, 20).padding(.bottom, 14)
            }
            ModDialogRows(state: state, width: width, showsPicture: state.question.picture?.isWide == true)
                .onGeometryChange(for: CGSize.self) { $0.size } action: { heights.middle = $0.height; width = $0.width }
                .padding(.horizontal, 20)
        }
        .scrollBounceBehavior(.basedOnSize)
        .scrollDismissesKeyboard(.interactively)
        .safeAreaInset(edge: .top, spacing: 0) {
            VStack(spacing: 14) {
                if !isTight { title }
                if state.question.isSearchable { FilterField(text: $state.query) }
            }
            .padding(.horizontal, 20).padding(.top, 26).padding(.bottom, 14)
            .background(Color.dialogSurface)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { if !isTight { heights.top = $0 } }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            ModDialogButtons(state: state).padding(.horizontal, 20).padding(.top, 14).padding(.bottom, 10)
                .background {
                    // 上沿淡出，看得出下面还有
                    VStack(spacing: 0) {
                        LinearGradient(colors: [.dialogSurface.opacity(0), .dialogSurface], startPoint: .top, endPoint: .bottom).frame(height: 14)
                        Color.dialogSurface
                    }
                    .ignoresSafeArea(edges: .bottom)
                }
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { heights.bottom = $0 }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { room = $0 }
        .frame(maxWidth: 620)
        .presentationDetents([.height(min(heights.top + heights.middle + heights.bottom + 8, 680)), .large])
        .presentationDragIndicator(.visible)
        .presentationBackground(Color.dialogSurface)
    }

    /// 方形的图放在标题左边，像一首歌的封面
    private var title: some View {
        let question = state.question
        return HStack(spacing: 14) {
            if let picture = question.picture, !picture.isWide {
                ModDialogPicture(picture: picture, width: 64, side: 64)
            } else if question.picture == nil, let badge = question.badge {
                ModBadgeTile(badge: badge, owner: question.owner, isDangerous: question.answers.first?.isDangerous == true, size: 48)
            }
            VStack(alignment: .leading, spacing: 4) {
                Text(verbatim: question.title).font(.title3.weight(.semibold)).lineLimit(3)
                ModByline(modName: question.modName, owner: question.owner, shown: question.picture == nil ? question.badge : nil)
            }
            Spacer(minLength: 0)
        }
    }
}

/// 屏幕中间的样子。只问一句话时图片放在最上面，还有列表或表单时跟着内容一起滚动，不占住地方
struct ModDialogCard: View {
    @State private var state: ModDialogState
    @State private var middle: CGFloat = 60
    @State private var head: CGFloat = 60
    /// 按钮和搜索框，一直在外面
    @State private var foot: CGFloat = 60
    let room: CGSize

    init(question: ModQuestion, room: CGSize) {
        _state = State(initialValue: ModDialogState(question))
        self.room = room
    }

    var body: some View {
        let question = state.question, width = min(380, room.width - 48), inner = width - 40, isPlain = state.isPlain
        let top = isPlain ? question.picture : nil, isCentered = isPlain && (top != nil || question.badge != nil)
        let hasRows = !isPlain || !question.message.isEmpty, body = hasRows ? middle : 0
        // 除掉按钮和四周，标题和内容一共能用多高
        let space = max(80, room.height - foot - 40 - 14 - 24)
        // 横屏、弹着键盘或者字很大时，标题和图片跟着内容一起滚，不然内容没有地方放，整块还会伸到屏幕外面
        let sinks = head + (hasRows ? min(body, 120) + 14 : 0) > space
        VStack(spacing: 14) {
            if !sinks { header(top, inner: inner, isCentered: isCentered) }
            if question.isSearchable { FilterField(text: $state.query) }
            if hasRows || sinks {
                ScrollView {
                    if sinks { header(top, inner: inner, isCentered: isCentered).padding(.bottom, hasRows ? 14 : 0) }
                    if hasRows {
                        ModDialogRows(state: state, width: inner, showsPicture: top == nil, isCentered: isCentered)
                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { middle = $0 }
                    }
                }
                .scrollBounceBehavior(.basedOnSize)
                .scrollDismissesKeyboard(.interactively)
                .frame(maxHeight: sinks ? min(head + 14 + body, space) : min(body, max(120, min(room.height * 0.72 - 190, space - head - 14))))
            }
            ModDialogButtons(state: state).padding(.top, 4)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { foot = $0 + (question.isSearchable ? 50 : 0) }
        }
        .padding(20)
        .modifier(ModCardSurface(width: width))
    }

    private func header(_ picture: NeriCore.ModPicture?, inner: CGFloat, isCentered: Bool) -> some View {
        let question = state.question
        return VStack(alignment: isCentered ? .center : .leading, spacing: 6) {
            if let picture {
                ModDialogPicture(picture: picture, width: inner).padding(.bottom, 8)
            } else if question.picture == nil, let badge = question.badge {
                ModBadgeTile(badge: badge, owner: question.owner, isDangerous: question.answers.first?.isDangerous == true).padding(.bottom, 6)
            }
            Text(verbatim: question.title).font(.headline).multilineTextAlignment(isCentered ? .center : .leading).fixedSize(horizontal: false, vertical: true)
            ModByline(modName: question.modName, owner: question.owner, shown: question.picture == nil ? question.badge : nil)
        }
        .frame(maxWidth: .infinity, alignment: isCentered ? .center : .leading)
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { head = $0 }
    }
}

private extension Color {
    /// 用实色：半透明的底和滚动的列表叠在一起时，灰色的小字会看不见
    static let dialogSurface = Color(.secondarySystemGroupedBackground)
}

/// 浮在屏幕中间的一块
private struct ModCardSurface: ViewModifier {
    let width: CGFloat

    func body(content: Content) -> some View {
        content
            .frame(width: width)
            .background(Color.dialogSurface, in: .rect(cornerRadius: 30, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: 30, style: .continuous).strokeBorder(.primary.opacity(0.08), lineWidth: 0.5) }
            .shadow(color: .black.opacity(0.22), radius: 34, y: 14)
            .accessibilityAddTraits(.isModal)
    }
}

/// 模组正在做的一件事。点到外面不算取消，免得做到一半被误停
struct ModWorkCard: View {
    let work: ModWork
    let room: CGSize
    @State private var step: ModWorkStep?
    @State private var watching: NeriCore.Subscription?
    /// 说明出现过以后一直留着两行的位置，文字变长变短时不会跳
    @State private var hadMessage = false

    var body: some View {
        VStack(spacing: 16) {
            VStack(spacing: 6) {
                if let badge = work.badge { ModBadgeTile(badge: badge, owner: work.owner).padding(.bottom, 6) }
                Text(verbatim: work.title).font(.headline).multilineTextAlignment(.center)
                ModByline(modName: work.modName, owner: work.owner, shown: work.badge)
            }
            VStack(spacing: 10) {
                if let value = step?.value?.doubleValue {
                    ProgressView(value: min(1, max(0, value))).animation(Motion.gentle, value: value)
                    Text(value, format: .percent.precision(.fractionLength(0))).font(.footnote.monospacedDigit()).foregroundStyle(.secondary).contentTransition(.numericText())
                } else {
                    ProgressView().controlSize(.large).padding(.vertical, 4)
                }
                if hadMessage {
                    Text(verbatim: step?.message ?? "").font(.subheadline).foregroundStyle(.secondary).lineLimit(2, reservesSpace: true).multilineTextAlignment(.center).frame(maxWidth: .infinity)
                }
            }
            Button { work.cancel() } label: {
                (work.cancelLabel.isEmpty ? Text("取消") : Text(verbatim: work.cancelLabel)).foregroundStyle(Color.primary).frame(maxWidth: .infinity).padding(.vertical, 6)
            }
            .buttonStyle(.bordered).buttonBorderShape(.capsule).tint(.gray)
        }
        .padding(20)
        .modifier(ModCardSurface(width: min(340, room.width - 48)))
        .onAppear {
            watching = work.observe { next in
                MainActor.assumeIsolated {
                    step = next
                    if !next.message.isEmpty { hadMessage = true }
                }
            }
        }
        .onDisappear { watching?.cancel() }
    }
}
