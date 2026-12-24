import NeriCore
import SwiftUI

/// 装在别的内容块里面的一块，边距由外面那一块决定。长列表在这里不能边滚边画，所以只画前面的
struct ModInsideView: View {
    let slot: ModPageSlot
    let model: ModPageModel
    let look: ModPageLook
    /// 外面那一块让它占满哪几个方向
    var fill: Axis.Set = []

    var body: some View {
        switch slot.part {
        case let part as ModPart.Box: ModBoxView(part: part, model: model, look: look, fill: fill)
        case let part as ModPart.Paragraph: ModParagraph(part: part, session: model.session, fill: fill)
        case let part as ModPart.Picture: ModPhotoView(part: part, session: model.session, fill: fill)
        case let part as ModPart.Icon: ModIconView(part: part, session: model.session, fill: fill)
        case let part as ModPart.Grid:
            ModGridLines(columns: Int(part.columns), minWidth: CGFloat(part.minWidth), gap: CGFloat(part.gap)) {
                ForEach(ModPageSlot.arrange(part.parts, isInside: true)) { ModInsideView(slot: $0, model: model, look: look, fill: .horizontal) }
            }
        case is ModPart.Divider, is ModPart.Space, is ModPart.Chips, is ModPart.Buttons: part(0)
        default: ModMeasured { part($0) }
        }
    }

    private func part(_ width: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 0) { ModPartView(slot: slot, model: model, look: look, width: width, isInside: true) }
    }
}

/// 要先知道有多宽才能画的内容
private struct ModMeasured<Content: View>: View {
    @ViewBuilder let content: (CGFloat) -> Content
    @State private var width: CGFloat = 0

    var body: some View {
        VStack(spacing: 0) {
            Color.clear.frame(height: 0).onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            if width > 0 { content(width) }
        }
    }
}

/// 自由排版的一块
struct ModBoxView: View {
    let part: ModPart.Box
    let model: ModPageModel
    let look: ModPageLook
    var fill: Axis.Set = []

    var body: some View {
        let style = part.style, own = style.filled(fill)
        inside(own)
            .environment(\.pageInset, 0)
            .modifier(ModBoxLook(style: style, fill: fill))
            .modifier(ModTouches(part: part, holdsButtons: part.parts.contains(where: \.isPressable), session: model.session))
            .animation(part.isAnimated ? Motion.gentle : nil, value: style)
    }

    @ViewBuilder
    private func inside(_ own: Axis.Set) -> some View {
        let style = part.style, gap = CGFloat(style.gap), align = ModAlign(style.align), justify = ModJustify(style.justify), slots = ModPageSlot.arrange(part.parts, isInside: true)
        switch part.layout {
        case .row:
            ModLine(isRow: true, gap: gap, align: align, justify: justify, fill: own) {
                ForEach(slots) { slot in
                    let weight = slot.part.weight, wide: Axis.Set = weight == nil ? [] : .horizontal, tall: Axis.Set = align == .stretch ? .vertical : []
                    child(slot, wide.union(tall)).layoutValue(key: ModWeight.self, value: weight)
                }
            }
        case .stack: ModPile(align: align, justify: justify, fill: own) { ForEach(slots) { child($0, []) } }
        case .flow: ModFlow(gap: gap, justify: justify, fillsWidth: own.contains(.horizontal)) { ForEach(slots) { child($0, []) } }
        default:
            ModLine(isRow: false, gap: gap, align: align, justify: justify, fill: own) {
                // 连在一起的控件和列表还是拼成一张卡片，中间不留空
                ForEach(ModPageSlot.joined(slots), id: \.first!.id) { group in
                    let wide: Axis.Set = align == .stretch ? .horizontal : []
                    if group.count == 1 {
                        let weight = own.contains(.vertical) ? group[0].part.weight : nil
                        child(group[0], wide.union(weight == nil ? [] : .vertical)).layoutValue(key: ModWeight.self, value: weight)
                    } else {
                        VStack(spacing: 0) { ForEach(group) { child($0, wide) } }
                    }
                }
            }
        }
    }

    private func child(_ slot: ModPageSlot, _ fill: Axis.Set) -> some View { ModInsideView(slot: slot, model: model, look: look, fill: fill) }
}

private extension ModsViewStyle {
    /// 大小已经定下来的方向，里面的内容要按它排开
    func filled(_ given: Axis.Set) -> Axis.Set {
        var fill = given
        if width != nil || ratio != nil { fill.insert(.horizontal) }
        if height != nil || ratio != nil { fill.insert(.vertical) }
        return fill
    }
}

private extension ModPart {
    var ownStyle: ModsViewStyle? {
        switch self {
        case let part as ModPart.Box: part.style
        case let part as ModPart.Paragraph: part.box
        case let part as ModPart.Picture: part.box
        case let part as ModPart.Icon: part.box
        default: nil
        }
    }

    var weight: CGFloat? { ownStyle?.weight.map { CGFloat($0.floatValue) } }

    /// 里面有自己能点的东西
    var isPressable: Bool {
        switch self {
        case let part as ModPart.Box: part.press != nil || part.longPress != nil || part.parts.contains(where: \.isPressable)
        case let part as ModPart.Paragraph: part.rich.contains { $0.spans.contains { $0.url != nil || $0.press != nil } }
        case let part as ModPart.Picture: part.press != nil
        case let part as ModPart.Icon: part.press != nil
        case let part as ModPart.Grid: part.parts.contains(where: \.isPressable)
        case is ModPart.Heading, is ModPart.Progress, is ModPart.Stats, is ModPart.Bars, is ModPart.Chart, is ModPart.Divider, is ModPart.Space: false
        default: true
        }
    }
}

/// 整块能点、能长按。里面还有按钮时不能套成一个大按钮，不然里面的点不到
private struct ModTouches: ViewModifier {
    let part: ModPart.Box
    let holdsButtons: Bool
    let session: ModPageSession
    @State private var isPressed = false

    @ViewBuilder
    func body(content: Content) -> some View {
        if let press = part.press, part.longPress == nil, !holdsButtons {
            Button { session.act(press: press) } label: { content.contentShape(.rect) }
                .buttonStyle(.pressable(0.97))
                .modifier(ModNamed(title: part.title))
        } else if part.press != nil || part.longPress != nil {
            content
                .contentShape(.rect)
                .scaleEffect(isPressed ? 0.97 : 1)
                .animation(Motion.snappy, value: isPressed)
                .onTapGesture { if let press = part.press { session.act(press: press) } }
                .onLongPressGesture(minimumDuration: 0.45, maximumDistance: 12) { if let press = part.longPress { session.act(press: press) } } onPressingChanged: { isPressed = $0 }
                .accessibilityElement(children: holdsButtons ? .contain : .combine)
                .accessibilityAddTraits(.isButton)
                .accessibilityAction { if let press = part.press { session.act(press: press) } }
                .modifier(ModNamed(title: part.title))
        } else {
            content.modifier(ModNamed(title: part.title))
        }
    }
}

private struct ModNamed: ViewModifier {
    let title: String
    @ViewBuilder
    func body(content: Content) -> some View { if title.isEmpty { content } else { content.accessibilityElement(children: .combine).accessibilityLabel(Text(verbatim: title)) } }
}

struct ModIconView: View {
    let part: ModPart.Icon
    let session: ModPageSession
    var fill: Axis.Set = []
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent

    var body: some View {
        if let art = ModArt(part.shapes) {
            let glyph = ModGlyph(art: art, size: part.size).foregroundStyle(part.color.map { AnyShapeStyle(app.palette(onAccent).color($0)) } ?? AnyShapeStyle(.foreground))
            if let press = part.press {
                Button { session.act(press: press) } label: { glyph.modifier(ModBoxLook(style: part.box, fill: fill)).contentShape(.rect) }
                    .buttonStyle(.pressable)
                    .accessibilityLabel(Text(verbatim: part.title))
            } else {
                glyph.modifier(ModBoxLook(style: part.box, fill: fill)).accessibilityLabel(Text(verbatim: part.title)).accessibilityHidden(part.title.isEmpty)
            }
        }
    }
}

/// 装在别的内容块里的图片，大小由它自己的样式或者外面那一块决定
struct ModPhotoView: View {
    let part: ModPart.Picture
    let session: ModPageSession
    var fill: Axis.Set = []

    var body: some View {
        let style = part.box, isSized = style.width != nil || style.height != nil || style.ratio != nil || fill.contains(.vertical)
        let picture = VStack(spacing: 8) {
            Color.clear
                .modifier(ModRatio(ratio: isSized ? nil : max(0.2, part.ratio)))
                .overlay { GeometryReader { ModPlainPicture(reference: part.url, size: $0.size) } }
                .modifier(ModSoftCorners(isOn: style.corners.isEmpty))
            if !part.caption.isEmpty { Text(verbatim: part.caption).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center) }
        }
        .modifier(ModBoxLook(style: style, fill: fill))
        if let press = part.press {
            Button { session.act(press: press) } label: { picture.contentShape(.rect) }.buttonStyle(.pressable(0.97)).accessibilityLabel(Text(verbatim: part.caption))
        } else {
            picture.accessibilityLabel(Text(verbatim: part.caption)).accessibilityHidden(part.caption.isEmpty)
        }
    }
}

/// 没有描边的图，铺满给它的地方
private struct ModPlainPicture: View {
    let reference: String?
    let size: CGSize

    var body: some View {
        WebPicture(reference: reference, size: size, symbol: nil).background(.fill.tertiary)
    }
}

private struct ModRatio: ViewModifier {
    let ratio: Double?
    @ViewBuilder
    func body(content: Content) -> some View { if let ratio { content.aspectRatio(ratio, contentMode: .fit) } else { content } }
}

private struct ModSoftCorners: ViewModifier {
    let isOn: Bool
    @ViewBuilder
    func body(content: Content) -> some View { if isOn { content.clipShape(.rect(cornerRadius: 14, style: .continuous)) } else { content.clipped() } }
}
