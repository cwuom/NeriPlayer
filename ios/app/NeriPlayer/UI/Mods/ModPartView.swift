import NeriCore
import SwiftUI

/// 页面上的一块。长列表的每一行都是单独的一项，滚动时只画看得见的
struct ModPartView: View {
    let slot: ModPageSlot
    let model: ModPageModel
    let look: ModPageLook
    let width: CGFloat
    /// 装在别的内容块里，长列表只画前面的
    var isInside = false
    @Environment(AppModel.self) private var app
    @Environment(\.pageInset) private var inset

    private var session: ModPageSession { model.session }

    var body: some View {
        switch slot.part {
        case let part as ModPart.Rows: rows(part)
        case let part as ModPart.Songs: songs(part)
        case let part as ModPart.Covers: covers(part)
        case let part as ModPart.Grid: grid(part)
        default: single.padding(.top, slot.gap)
        }
    }

    // MARK: 列表

    @ViewBuilder
    private func rows(_ part: ModPart.Rows) -> some View {
        // 有一行带封面时，只有图标的行也留出封面那么宽，文字才对得齐
        let items = part.items.prefix(most), last = items.count - 1, side: CGFloat = items.contains { $0.cover != nil } ? 46 : 26
        ForEach(Array(items.enumerated()), id: \.element.key) { index, row in
            let endsCard = index == last && !slot.joinsNext && !hasFooter(part.more)
            ModLineView(row: row, side: side, look: look) { session.act(press: $0) }
                .modifier(ModPanel(isFirst: index == 0 && !slot.joinsPrevious, isLast: endsCard, inset: row.hasPicture ? 28 + side : 16))
                .padding(.top, index == 0 ? slot.gap : 0)
        }
        if hasFooter(part.more) { footer(part.key, part.more, after: part.items.count).modifier(ModPanel(isFirst: false, isLast: !slot.joinsNext, inset: 16)) }
    }

    private var most: Int { isInside ? 50 : .max }
    private func hasFooter(_ more: ModMore) -> Bool { more != .none && !isInside }

    @ViewBuilder
    private func songs(_ part: ModPart.Songs) -> some View {
        let list = part.songs
        if part.paged > 0 {
            SongPages(songs: list, most: Int(part.paged), isNumbered: part.isNumbered) { press(part, $0) }.padding(.top, slot.gap)
        } else if part.rows > 0 {
            songShelf(part)
        } else {
            ForEach(Array(list.prefix(most).enumerated()), id: \.offset) { index, _ in
                song(part, index)
                    .padding(.leading, inset)
                    .padding(.trailing, max(0, inset - 12))
                    .padding(.vertical, 6)
                    .padding(.top, index == 0 ? max(0, slot.gap - 6) : 0)
            }
            if hasFooter(part.more) { footer(part.key, part.more, after: list.count) }
        }
    }

    private func song(_ part: ModPart.Songs, _ index: Int) -> some View {
        SongRow(song: part.songs[index], number: part.isNumbered ? index + 1 : nil) { press(part, index) }
    }

    private func press(_ part: ModPart.Songs, _ index: Int) {
        if part.isHandledByMod { session.act(part: part, song: part.songs[index]) } else { app.player.play(part.songs, at: index) }
    }

    /// 几首一列地横着排，露出下一列的一点边，看得出还能往旁边滑
    private func songShelf(_ part: ModPart.Songs) -> some View {
        let count = part.songs.count, rows = Int(part.rows), side = width < 520 ? width * 0.88 : width / (width / 340).rounded(.down) * 0.96
        return Rail(stride(from: 0, to: count, by: rows), id: \.self, spacing: 16) { start in
            VStack(spacing: 12) { ForEach(start..<min(start + rows, count), id: \.self) { song(part, $0) } }.frame(width: side)
        } tail: {
            if part.more != .none { footer(part.key, part.more, after: count).frame(width: 120, height: 72) }
        }
        .padding(.top, slot.gap)
    }

    private func grid(_ part: ModPart.Grid) -> some View {
        let gap = CGFloat(part.gap), columns = ModGridLines.count(Int(part.columns), minWidth: part.minWidth, gap: gap, in: width - inset * 2), slots = ModPageSlot.arrange(part.parts, isInside: true)
        return ForEach(Array(stride(from: 0, to: slots.count, by: columns)), id: \.self) { start in
            ModGridLines(columns: columns, minWidth: 0, gap: gap) {
                ForEach(slots[start..<min(start + columns, slots.count)]) { ModInsideView(slot: $0, model: model, look: look, fill: .horizontal) }
            }
            .environment(\.pageInset, 0)
            .padding(.horizontal, inset)
            .padding(.top, start == 0 ? slot.gap : gap)
        }
    }

    @ViewBuilder
    private func covers(_ part: ModPart.Covers) -> some View {
        if part.isGrid {
            let columns = ModCoverCard.columns(part.shape, in: width - inset * 2), items = Array(part.items.prefix(most)), gap = ModCoverCard.gap
            let side = max(0, (width - inset * 2 - gap * CGFloat(columns - 1)) / CGFloat(columns))
            ForEach(Array(stride(from: 0, to: items.count, by: columns)), id: \.self) { start in
                HStack(alignment: .top, spacing: gap) {
                    ForEach(items[start..<min(start + columns, items.count)], id: \.key) { card($0, part.shape, side) }
                }
                .padding(.horizontal, inset)
                .padding(.top, start == 0 ? slot.gap : 18)
            }
            if hasFooter(part.more) { footer(part.key, part.more, after: part.items.count) }
        } else {
            let side = ModCoverCard.width(part.shape), items = part.items, rows = max(1, Int(part.rows))
            // 写了几行时上下叠着排
            Rail(stride(from: 0, to: items.count, by: rows), id: \.self, words: { items[$0..<min($0 + rows, items.count)].reduce(0) { $0 + cardWords($1.title, $1.count > 0 ? "1" : $1.detail) } }) { start in
                VStack(spacing: 14) { ForEach(items[start..<min(start + rows, items.count)], id: \.key) { card($0, part.shape, side) } }
            } tail: {
                if part.more != .none { footer(part.key, part.more, after: part.items.count).frame(width: side, height: side / ModCoverCard.ratio(part.shape)) }
            }
            .padding(.top, slot.gap)
        }
    }

    private func card(_ cover: NeriCore.ModPageCover, _ shape: ModCoverShape, _ side: CGFloat) -> some View {
        ModCoverCard(cover: cover, shape: shape, width: side, look: look) { session.act(press: $0) }
    }

    /// 翻到底了自动接着取，没取到时点一下重试
    @ViewBuilder
    private func footer(_ key: String, _ more: ModMore, after count: Int) -> some View {
        if more == .failed {
            Button { session.more(key: key) } label: {
                Label("后面的内容没能取到", systemImage: "arrow.clockwise").font(.subheadline).frame(maxWidth: .infinity, minHeight: 44)
            }
            .padding(.horizontal, inset)
        } else {
            ModMoreSpinner(count: count) { session.more(key: key) }
        }
    }

    // MARK: 单独的一块

    @ViewBuilder
    private var single: some View {
        switch slot.part {
        case let part as ModPart.Heading: heading(part)
        case let part as ModPart.Paragraph: ModParagraph(part: part, session: session)
        case let part as ModPart.Note: note(part)
        case let part as ModPart.Picture: picture(part)
        case let part as ModPart.Buttons:
            FlowLayout(spacing: 10) { ForEach(Array(part.items.enumerated()), id: \.offset) { _, key in ModKeyButton(key: key, model: model) } }.padding(.horizontal, inset)
        case let part as ModPart.Tabs: ModTabsView(options: part.options, chosen: Int(part.selected)) { session.pick(key: part.key, index: Int32($0)) }
        case let part as ModPart.Pager: ModTabsView(options: part.options, chosen: Int(part.selected)) { session.pick(key: part.key, index: Int32($0)) }
        case let part as ModPart.Chips: ModChipsView(part: part) { session.pick(key: part.key, index: Int32($0)) }
        case let part as ModPart.Hero: ModHeroView(part: part, model: model, width: width)
        case let part as ModPart.Chart: ModChartView(part: part).modifier(panel)
        case let part as ModPart.Icon: ModIconView(part: part, session: session).padding(.horizontal, inset)
        case let part as ModPart.Box: ModBoxView(part: part, model: model, look: look).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, part.bleeds ? 0 : inset)
        case let part as ModPart.Input:
            if part.kind == .search { ModInputView(part: part, session: session).padding(.horizontal, inset) } else { ModInputView(part: part, session: session).modifier(panel) }
        case let part as ModPart.Toggle: ModToggleView(part: part, session: session).modifier(panel)
        case let part as ModPart.Select: ModSelectView(part: part, session: session).modifier(panel)
        case let part as ModPart.Slider: ModSliderView(part: part, session: session).modifier(panel)
        case let part as ModPart.Progress: ModProgressView(part: part).modifier(panel)
        case let part as ModPart.Bars: ModBarsView(part: part).modifier(panel)
        case let part as ModPart.Stats: ModStatsView(items: part.items, width: width)
        case is ModPart.Divider: Divider().padding(.horizontal, inset)
        case let part as ModPart.Space: Color.clear.frame(height: part.height)
        case let part as ModPart.Empty: empty(part)
        default: EmptyView()
        }
    }

    private var panel: ModPanel { ModPanel(isFirst: !slot.joinsPrevious, isLast: !slot.joinsNext, inset: 16) }

    @ViewBuilder
    private func heading(_ part: ModPart.Heading) -> some View {
        let words = words(part).contentShape(Rectangle().inset(by: -8))
        if let press = part.press, part.button == nil {
            Button { session.act(press: press) } label: { words }.buttonStyle(.pressable(0.98))
        } else if let press = part.press {
            // 右边还有自己的按钮，不能再套成一个大按钮
            words.onTapGesture { session.act(press: press) }.accessibilityAction { session.act(press: press) }
        } else {
            words
        }
    }

    private func words(_ part: ModPart.Heading) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            SectionTitle(Text(verbatim: part.text), opens: part.press != nil) { if let key = part.button { ModKeyButton(key: key, model: model, isPlain: true) } }
            if !part.detail.isEmpty { Text(verbatim: part.detail).font(.subheadline).foregroundStyle(.secondary).padding(.horizontal, inset) }
        }
    }

    private func note(_ part: ModPart.Note) -> some View {
        let tone = part.tone.look
        return HStack(alignment: .top, spacing: 12) {
            Image(systemName: tone.symbol).font(.body.weight(.semibold)).foregroundStyle(tone.color).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                if !part.title.isEmpty { Text(verbatim: part.title).font(.subheadline.weight(.semibold)) }
                if !part.text.isEmpty { Text(verbatim: part.text).font(.subheadline).foregroundStyle(part.title.isEmpty ? .primary : .secondary) }
                if let key = part.button { ModKeyButton(key: key, model: model).padding(.top, 6) }
            }
            .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(tone.color.opacity(0.12), in: .rect(cornerRadius: 18, style: .continuous))
        .padding(.horizontal, inset)
    }

    /// 图还没下载好时先按比例留出位置，下面的内容不会跳
    private func picture(_ part: ModPart.Picture) -> some View {
        let room = max(0, width - inset * 2), ratio = max(0.2, part.ratio), height = min(room / ratio, ratio < 1 ? 480 : 300)
        return VStack(spacing: 8) {
            Button { if let press = part.press { session.act(press: press) } } label: {
                WebPicture(reference: part.url, size: CGSize(width: min(room, height * ratio), height: height), cornerRadius: 18, symbol: "photo")
            }
            .buttonStyle(.pressable(0.98))
            .allowsHitTesting(part.press != nil)
            .accessibilityLabel(part.spoken)
            .accessibilityHidden(part.press == nil && part.caption.isEmpty)
            if !part.caption.isEmpty { Text(verbatim: part.caption).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center) }
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, inset)
    }

    private func empty(_ part: ModPart.Empty) -> some View {
        VStack(spacing: 8) {
            if let art = ModArt(part.shapes) { ModGlyph(art: art, size: 44).foregroundStyle(.secondary).padding(.bottom, 4) }
            if !part.title.isEmpty { Text(verbatim: part.title).font(.headline) }
            if !part.detail.isEmpty { Text(verbatim: part.detail).font(.subheadline).foregroundStyle(.secondary).frame(maxWidth: 420) }
            if let key = part.button { ModKeyButton(key: key, model: model).padding(.top, 8) }
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 32)
        .padding(.vertical, 40)
    }
}

extension ModTone {
    var look: (symbol: String, color: Color) {
        switch self {
        case .success: ("checkmark.circle.fill", .green)
        case .warning: ("exclamationmark.triangle.fill", .orange)
        case .error: ("xmark.octagon.fill", .red)
        default: ("info.circle.fill", .blue)
        }
    }
}

private extension NeriCore.ModPageRow {
    var hasPicture: Bool { cover != nil || !shapes.isEmpty }
}

/// 卡片的一段。上下相连的几段拼成一张，中间用细线隔开
private struct ModPanel: ViewModifier {
    let isFirst: Bool
    let isLast: Bool
    /// 细线从哪里开始，和文字对齐
    let inset: CGFloat
    @Environment(\.pageInset) private var margin

    func body(content: Content) -> some View {
        let top: CGFloat = isFirst ? 20 : 0, bottom: CGFloat = isLast ? 20 : 0
        content
            .padding(.horizontal, 16)
            .padding(.vertical, 11)
            .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
            .overlay(alignment: .bottom) { if !isLast { Divider().padding(.leading, inset) } }
            .background(.fill.quaternary, in: .rect(cornerRadii: .init(topLeading: top, bottomLeading: bottom, bottomTrailing: bottom, topTrailing: top), style: .continuous))
            .padding(.horizontal, margin)
    }
}

/// 列表里的一行
private struct ModLineView: View {
    let row: NeriCore.ModPageRow
    let side: CGFloat
    let look: ModPageLook
    let act: (ModPress) -> Void

    var body: some View {
        HStack(spacing: 4) {
            if let press = row.press, row.isEnabled {
                Button { act(press) } label: { content.contentShape(.rect) }.buttonStyle(.pressable(0.98))
            } else {
                content
            }
            // 这几个自己带着边距，和一行的边距叠在一起会离得太开
            if !row.buttons.isEmpty || !row.menu.isEmpty {
                HStack(spacing: 0) {
                    ForEach(Array(row.buttons.enumerated()), id: \.offset) { _, key in button(key) }
                    if !row.menu.isEmpty { menu }
                }
                .buttonStyle(.borderless)
                .padding(.trailing, -10)
            }
        }
        .disabled(!row.isEnabled)
        .opacity(row.isEnabled ? 1 : 0.45)
    }

    private func button(_ key: ModPageKey) -> some View {
        let isBusy = key.press.map(look.isRunning) ?? false
        return Button { if let press = key.press { act(press) } } label: {
            Group {
                if isBusy { PatientSpinner(size: .small) } else if let art = ModArt(key.shapes) { ModGlyph(art: art, size: 22) } else { Text(verbatim: key.title).font(.subheadline.weight(.semibold)).lineLimit(1).padding(.horizontal, 6) }
            }
            .frame(minWidth: 40, minHeight: 40)
            .contentShape(.rect)
        }
        .tint(key.style == .danger ? .red : nil)
        .disabled(!key.isEnabled || key.press == nil || isBusy)
        .accessibilityLabel(Text(verbatim: key.title))
    }

    private var menu: some View {
        Menu {
            ForEach(Array(row.menu.enumerated()), id: \.offset) { _, key in
                Button(role: key.style == .danger ? .destructive : nil) { if let press = key.press { act(press) } } label: {
                    if let art = ModArt(key.shapes) { Label { Text(verbatim: key.title) } icon: { Image(uiImage: art.image(size: 24)) } } else { Text(verbatim: key.title) }
                }
                .disabled(!key.isEnabled || key.press == nil)
            }
        } label: {
            Image(systemName: "ellipsis").font(.body.weight(.semibold)).foregroundStyle(.secondary).frame(width: 40, height: 40).contentShape(.rect)
        }
        .accessibilityLabel("更多操作")
    }

    private var content: some View {
        HStack(spacing: 12) {
            if row.cover != nil {
                ModFace(look: row.face, reference: row.cover, size: CGSize(width: side, height: side), cornerRadius: 8)
            } else if let art = ModArt(row.shapes) {
                ModGlyph(art: art, size: 24).foregroundStyle(row.isDangerous ? AnyShapeStyle(.red) : AnyShapeStyle(.tint)).frame(width: side)
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: row.title).foregroundStyle(row.isDangerous ? .red : .primary).lineLimit(2)
                if !row.detail.isEmpty { Text(verbatim: row.detail).font(.footnote).foregroundStyle(.secondary).lineLimit(4) }
            }
            .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
            if !row.value.isEmpty { Text(verbatim: row.value).font(.subheadline.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1).frame(maxWidth: 140, alignment: .trailing).fixedSize(horizontal: true, vertical: false) }
            if row.press.map(look.isRunning) == true { PatientSpinner(size: .small) } else if row.press?.opensPage == true, row.menu.isEmpty, row.buttons.isEmpty { Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary) }
        }
    }
}

/// 封面，没有载入时是带颜色的底和名字的第一个字
private struct ModFace: View {
    let look: ModLook
    let reference: String?
    let size: CGSize
    let cornerRadius: CGFloat

    var body: some View {
        WebPicture(reference: reference, size: size, cornerRadius: cornerRadius, symbol: nil)
            .background { ModTile(look: look, size: min(size.width, size.height), frame: size, cornerRadius: cornerRadius) }
    }
}

struct ModCoverCard: View {
    static let gap: CGFloat = 14
    let cover: NeriCore.ModPageCover
    let shape: ModCoverShape
    let width: CGFloat
    let look: ModPageLook
    let act: (ModPress) -> Void

    static func ratio(_ shape: ModCoverShape) -> CGFloat { shape == .wide ? 16 / 9 : 1 }

    static func width(_ shape: ModCoverShape) -> CGFloat {
        switch shape {
        case .wide: 236
        case .round: 112
        default: 148
        }
    }

    /// 一行放几个。手机竖着时，方的和宽的放两个，圆的放三个
    static func columns(_ shape: ModCoverShape, in width: CGFloat) -> Int {
        let smallest: CGFloat = shape == .wide ? 170 : shape == .round ? 104 : 150
        return min(8, max(2, Int((width + gap) / (smallest + gap))))
    }

    var body: some View {
        Group { if let press = cover.press { Button { act(press) } label: { content }.buttonStyle(.pressable(0.95)) } else { content } }
            .overlay(alignment: .topLeading) { overlay.frame(width: width, height: width / Self.ratio(shape), alignment: .bottomTrailing) }
    }

    /// 盖在封面上单独点的按钮，没有给图标时是播放
    @ViewBuilder
    private var overlay: some View {
        if let key = cover.overlay, let press = key.press, key.isEnabled {
            Button { act(press) } label: {
                Group {
                    if look.isRunning(press: press) { PatientSpinner(size: .small) } else if let art = ModArt(key.shapes) { ModGlyph(art: art, size: 20) } else { Image(systemName: "play.fill").font(.footnote) }
                }
                .foregroundStyle(Color.primary)
                .frame(width: 36, height: 36)
                .background(.regularMaterial, in: .circle)
                .padding(6)
                .contentShape(.circle)
            }
            .buttonStyle(.pressable)
            .accessibilityLabel(Text(verbatim: key.title))
        }
    }

    private var content: some View {
        let isRound = shape == .round, height = width / Self.ratio(shape)
        let detail = cover.detail.isEmpty && cover.count > 0 ? String(localized: "\(Int(cover.count)) 首") : cover.detail
        return VStack(alignment: isRound ? .center : .leading, spacing: 8) {
            ModFace(look: cover.face, reference: cover.cover, size: CGSize(width: width, height: height), cornerRadius: isRound ? width / 2 : 14)
                .overlay(alignment: .topLeading) {
                    if !cover.badge.isEmpty {
                        Text(verbatim: cover.badge).font(.caption2.weight(.semibold)).foregroundStyle(.white).lineLimit(1)
                            .padding(.horizontal, 8).padding(.vertical, 3).background(.black.opacity(0.56), in: .capsule).padding(8)
                    }
                }
            VStack(alignment: isRound ? .center : .leading, spacing: 2) {
                Text(verbatim: cover.title).font(.footnote.weight(.medium)).lineLimit(1)
                if !detail.isEmpty { Text(verbatim: detail).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
            }
        }
        .frame(width: width, alignment: isRound ? .center : .leading)
        .contentShape(.rect)
    }
}

/// 页面上的按钮。等了一会儿还没做完时，图标换成转圈
/// 看得见时就取下一页。取回来的太短、它还留在屏幕上时接着取
private struct ModMoreSpinner: View {
    let count: Int
    let load: () -> Void
    @State private var isVisible = false

    var body: some View {
        ProgressView().controlSize(.small).frame(maxWidth: .infinity, minHeight: 44)
            .onScrollVisibilityChange(threshold: 0.01) {
                isVisible = $0
                if $0 { load() }
            }
            .onChange(of: count) { if isVisible { load() } }
    }
}

struct ModKeyButton: View {
    let key: ModPageKey
    let model: ModPageModel
    /// 标题右边的只写字
    var isPlain = false

    var body: some View {
        let isBusy = key.press.map { model.look?.isRunning(press: $0) == true } ?? false
        Button(role: key.style == .danger ? .destructive : nil) { if let press = key.press { model.session.act(press: press) } } label: {
            HStack(spacing: 7) {
                if isBusy { PatientSpinner(size: .small) } else if let art = ModArt(key.shapes) { ModGlyph(art: art, size: 18) }
                Text(verbatim: key.title).lineLimit(1)
            }
            .font(.subheadline.weight(.semibold))
            .padding(.vertical, isPlain ? 0 : 3)
        }
        .modifier(ModKeyLook(style: isPlain ? .text : key.style))
        .disabled(!key.isEnabled || key.press == nil)
    }
}

private struct ModKeyLook: ViewModifier {
    let style: ModButtonStyle

    @ViewBuilder
    func body(content: Content) -> some View {
        switch style {
        case .primary: content.buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
        case .outline:
            content.buttonStyle(OutlinedButton())
        case .text: content.buttonStyle(.borderless)
        case .danger: content.buttonStyle(.bordered).buttonBorderShape(.capsule).tint(.red)
        default: content.buttonStyle(.bordered).buttonBorderShape(.capsule)
        }
    }
}

private struct OutlinedButton: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(.tint)
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            .overlay { Capsule().strokeBorder(.tint.opacity(0.5), lineWidth: 1) }
            .contentShape(.capsule)
            .opacity(!isEnabled ? 0.45 : configuration.isPressed ? 0.6 : 1)
            .scaleEffect(configuration.isPressed ? 0.95 : 1)
            .animation(Motion.snappy, value: configuration.isPressed)
    }
}

/// 几个选项短的排成一条分段，多了或者长了就排成能滑动的一行
private struct ModTabsView: View {
    let options: [ModPageOptionLook]
    let chosen: Int
    let pick: (Int) -> Void
    @Environment(\.pageInset) private var inset
    @State private var selected = 0

    var body: some View {
        Group {
            // 分段里放不下图标，有图标时也排成一行
            if options.count <= 4, options.reduce(0, { $0 + $1.title.count }) <= 28, options.allSatisfy(\.shapes.isEmpty) {
                Picker(selection: .init(get: { selected }, set: { choose($0) })) {
                    ForEach(options, id: \.index) { Text(verbatim: $0.title).tag(Int($0.index)) }
                } label: { EmptyView() }
                .pickerStyle(.segmented)
                .labelsHidden()
                .padding(.horizontal, inset)
            } else {
                ScrollView(.horizontal) {
                    HStack(spacing: 8) {
                        ForEach(options, id: \.index) { option in Chip(title: Text(verbatim: option.title), art: ModArt(option.shapes), isSelected: Int(option.index) == selected) { choose(Int(option.index)) } }
                    }
                }
                .contentMargins(.horizontal, inset, for: .scrollContent)
                .scrollIndicators(.hidden)
            }
        }
        .onChange(of: chosen, initial: true) { selected = chosen }
    }

    /// 马上显示用户选的，不等脚本
    private func choose(_ index: Int) {
        guard index != selected else { return }
        selected = index
        pick(index)
    }
}

/// 一排小圆角按钮，放不下时左右滑，或者换行
private struct ModChipsView: View {
    let part: ModPart.Chips
    let pick: (Int) -> Void
    @Environment(\.pageInset) private var inset

    var body: some View {
        if part.wraps {
            ModFlow(gap: 8, justify: .start, fillsWidth: true) { chips }.padding(.horizontal, inset)
        } else {
            ScrollView(.horizontal) { HStack(spacing: 8) { chips } }.contentMargins(.horizontal, inset, for: .scrollContent).scrollIndicators(.hidden)
        }
    }

    private var chips: some View {
        let picked = Set(part.picked.map(\.intValue))
        return ForEach(part.options, id: \.index) { option in
            Chip(title: Text(verbatim: option.title), art: ModArt(option.shapes), isSelected: picked.contains(Int(option.index))) { pick(Int(option.index)) }
        }
    }
}

private struct ModPartLabel: View {
    let title: String
    let detail: String
    var shapes: [ModShape] = []

    var body: some View {
        HStack(spacing: 12) {
            if let art = ModArt(shapes) { ModGlyph(art: art, size: 24).foregroundStyle(.tint) }
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: title)
                if !detail.isEmpty { Text(verbatim: detail).font(.footnote).foregroundStyle(.secondary) }
            }
        }
    }
}

private struct ModToggleView: View {
    let part: ModPart.Toggle
    let session: ModPageSession
    @State private var isOn = false

    var body: some View {
        Toggle(isOn: .init(get: { isOn }, set: { isOn = $0; session.setSwitch(key: part.key, isOn: $0) })) { ModPartLabel(title: part.title, detail: part.detail, shapes: part.shapes) }
            .disabled(!part.isEnabled)
            // 脚本那边没存好时会退回原来的样子
            .onChange(of: part, initial: true) { isOn = part.isOn }
    }
}

private struct ModSelectView: View {
    let part: ModPart.Select
    let session: ModPageSession
    @State private var selected = -1

    var body: some View {
        HStack(spacing: 12) {
            ModPartLabel(title: part.title, detail: part.detail, shapes: part.shapes)
            Spacer(minLength: 0)
            Picker(selection: .init(get: { selected }, set: { selected = $0; session.pick(key: part.key, index: Int32($0)) })) {
                ForEach(part.options, id: \.index) { Text(verbatim: $0.title).tag(Int($0.index)) }
            } label: { Text(verbatim: part.title) }
            .labelsHidden()
            .padding(.trailing, -12)
        }
        .disabled(!part.isEnabled)
        .onChange(of: part, initial: true) { selected = Int(part.selected) }
    }
}

private struct ModSliderView: View {
    let part: ModPart.Slider
    let session: ModPageSession
    @State private var value = 0.0
    @State private var isDragging = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline) {
                ModPartLabel(title: part.title, detail: part.detail)
                Spacer(minLength: 0)
                Text(verbatim: words).font(.subheadline.monospacedDigit()).foregroundStyle(.tint)
            }
            Slider(value: $value, in: part.min...max(part.max, part.min + .leastNonzeroMagnitude)) { editing in
                isDragging = editing
                if !editing { session.setNumber(key: part.key, value: value) }
            }
            .accessibilityLabel(Text(verbatim: part.title))
            .accessibilityValue(Text(verbatim: words))
        }
        .disabled(!part.isEnabled)
        .onChange(of: part, initial: true) { if !isDragging { value = part.value } }
    }

    /// 和松手以后交出去的是同一个数
    private var words: String {
        let step = part.step, shown = step > 0 ? min(part.max, part.min + ((value - part.min) / step).rounded() * step) : value
        let digits = step > 0 ? (0...3).first { abs((step * pow(10, Double($0))).rounded() - step * pow(10, Double($0))) < 1e-6 } ?? 3 : 2
        return shown.formatted(.number.precision(.fractionLength(0...digits))) + part.unit
    }
}

private struct ModProgressView: View {
    let part: ModPart.Progress

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Text(verbatim: part.title)
                Spacer(minLength: 0)
                if let value = part.value?.doubleValue {
                    Text(value, format: .percent.precision(.fractionLength(0))).font(.subheadline.monospacedDigit()).foregroundStyle(.tint).contentTransition(.numericText())
                } else {
                    ProgressView().controlSize(.small)
                }
            }
            if let value = part.value?.doubleValue { ProgressView(value: min(1, max(0, value))) }
            if !part.detail.isEmpty { Text(verbatim: part.detail).font(.footnote).foregroundStyle(.secondary) }
        }
    }
}

private struct ModBarsView: View {
    let part: ModPart.Bars

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            ForEach(part.items, id: \.index) { bar in
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 12) {
                        Text(verbatim: bar.title).font(.subheadline).lineLimit(1)
                        Spacer(minLength: 0)
                        if !bar.label.isEmpty { Text(verbatim: bar.label).font(.footnote.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1) }
                    }
                    Capsule().fill(.fill.tertiary).frame(height: 8).overlay(alignment: .leading) {
                        GeometryReader { proxy in if bar.fraction > 0 { Capsule().fill(.tint).frame(width: max(8, proxy.size.width * min(1, bar.fraction))) } }
                    }
                }
                .accessibilityElement(children: .combine)
            }
        }
        .padding(.vertical, 3)
    }
}

/// 数字一格一格摆开，手机上一行两三个，平板上四个
private struct ModStatsView: View {
    let items: [NeriCore.ModPageStat]
    let width: CGFloat
    @Environment(\.pageInset) private var inset

    var body: some View {
        let columns = width >= 600 ? min(4, items.count) : items.count == 3 ? 3 : min(2, items.count)
        Grid(horizontalSpacing: 10, verticalSpacing: 10) {
            ForEach(Array(stride(from: 0, to: items.count, by: max(1, columns))), id: \.self) { start in
                GridRow {
                    ForEach(start..<start + columns, id: \.self) { index in if index < items.count { tile(items[index]) } else { Color.clear.gridCellUnsizedAxes(.vertical) } }
                }
            }
        }
        .padding(.horizontal, inset)
    }

    private func tile(_ stat: NeriCore.ModPageStat) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            if let art = ModArt(stat.shapes) { ModGlyph(art: art, size: 20).foregroundStyle(.tint).padding(.bottom, 6) }
            Text(verbatim: stat.value).font(.title2.weight(.bold).monospacedDigit()).contentTransition(.numericText()).lineLimit(1).minimumScaleFactor(0.5)
            Text(verbatim: stat.title).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
            if !stat.detail.isEmpty { Text(verbatim: stat.detail).font(.caption).foregroundStyle(.tint).lineLimit(2) }
        }
        .padding(14)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(.fill.quaternary, in: .rect(cornerRadius: 16, style: .continuous))
        .accessibilityElement(children: .combine)
    }
}

/// 输入框。每敲一个字都马上记下来，停一下才告诉脚本
private struct ModInputView: View {
    let part: ModPart.Input
    let session: ModPageSession
    @State private var text = ""
    @FocusState private var isFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if part.kind != .search, !part.title.isEmpty { Text(verbatim: part.title).font(.footnote.weight(.medium)).foregroundStyle(.secondary) }
            if part.kind == .search {
                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                    field.submitLabel(.search)
                    if !text.isEmpty { Button("清空", systemImage: "xmark.circle.fill") { text = "" }.labelStyle(.iconOnly).foregroundStyle(.tertiary) }
                }
                .padding(.horizontal, 14)
                .frame(minHeight: 44)
                .background(.fill.tertiary, in: .capsule)
            } else {
                field
            }
            if part.kind == .password { Text("填写的内容会交给「\(session.owner)」，不要填其他应用的密码").font(.footnote).foregroundStyle(.orange) }
        }
        .onChange(of: text) { if text != session.textOf(key: part.key) { session.type(key: part.key, text: text) } }
        // 脚本回得慢时，这里拿到的可能是几个字以前的，以记着的为准
        .onChange(of: part, initial: true) {
            let now = session.textOf(key: part.key)
            if now != text { text = now }
        }
    }

    @ViewBuilder
    private var field: some View {
        let hint = Text(verbatim: part.placeholder.isEmpty ? part.title : part.placeholder)
        Group {
            switch part.kind {
            case .password: SecureField(text: $text) { hint }.textContentType(.none)
            case .multiline: TextField(text: $text, axis: .vertical) { hint }.lineLimit(3...8)
            case .number: TextField(text: $text) { hint }.keyboardType(.numbersAndPunctuation)
            default: TextField(text: $text) { hint }
            }
        }
        .focused($isFocused)
        .autocorrectionDisabled(part.kind != .text && part.kind != .multiline)
        .textInputAutocapitalization(part.kind == .password ? .never : nil)
        .onSubmit { session.submit(key: part.key, text: text) }
    }
}
