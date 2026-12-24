import NeriCore
import SwiftUI

/// 一段文字。直接写在页面上时占满一行，装在别的内容块里时只占它需要的地方
struct ModParagraph: View {
    let part: ModPart.Paragraph
    let session: ModPageSession
    var fill: Axis.Set = []
    @Environment(\.pageInset) private var inset

    var body: some View {
        let isWide = inset > 0 || fill.contains(.horizontal) || part.box.width != nil
        words
            .multilineTextAlignment(align.text)
            .modifier(ModWide(isOn: isWide, alignment: .init(horizontal: align.side, vertical: .top)))
            .modifier(ModBoxLook(style: part.box, fill: fill))
            .modifier(ModSelectable(isOn: part.isSelectable || part.style == .code))
            .padding(.horizontal, inset)
    }

    private var align: (text: TextAlignment, side: HorizontalAlignment) {
        switch part.look.align {
        case .some(.center): (.center, .center)
        case .some(.end): (.trailing, .trailing)
        case .some: (.leading, .leading)
        case .none: part.isCentered ? (.center, .center) : (.leading, .leading)
        }
    }

    @ViewBuilder
    private var words: some View {
        if !part.rich.isEmpty {
            VStack(alignment: align.side, spacing: 8) {
                ForEach(Array(part.rich.enumerated()), id: \.offset) { _, passage in ModPassageView(passage: passage, look: ModWordLook(part), session: session) }
            }
        } else if part.style == .code {
            Text(verbatim: part.text).modifier(ModWordLook(part)).modifier(ModCodeBox())
        } else {
            Text(verbatim: part.text).modifier(ModWordLook(part))
        }
    }
}

private struct ModWide: ViewModifier {
    let isOn: Bool
    let alignment: Alignment
    @ViewBuilder
    func body(content: Content) -> some View { if isOn { content.frame(maxWidth: .infinity, alignment: alignment) } else { content } }
}

private struct ModSelectable: ViewModifier {
    let isOn: Bool
    @ViewBuilder
    func body(content: Content) -> some View { if isOn { content.textSelection(.enabled) } else { content } }
}

private struct ModCodeBox: ViewModifier {
    func body(content: Content) -> some View { content.padding(12).background(.fill.quaternary, in: .rect(cornerRadius: 12, style: .continuous)) }
}

/// 字号、粗细、颜色和最多几行。没写的跟着这一段的种类走
private struct ModWordLook: ViewModifier {
    let style: ModTextStyle
    let look: ModsPageTextLook
    /// 列表的小圆点和引用用淡一点的颜色
    var isQuiet = false
    var font: Font?
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent

    init(_ part: ModPart.Paragraph) { (style, look) = (part.style, part.look) }

    func with(font: Font? = nil, isQuiet: Bool = false) -> ModWordLook {
        var next = self
        next.font = font
        next.isQuiet = isQuiet
        return next
    }

    func body(content: Content) -> some View {
        content
            .font(font ?? own)
            .foregroundStyle(ink)
            .lineLimit(look.lines == 0 ? nil : Int(look.lines))
            .fixedSize(horizontal: false, vertical: look.lines == 0)
    }

    private var ink: AnyShapeStyle {
        if isQuiet { return AnyShapeStyle(.secondary) }
        if let color = look.color { return AnyShapeStyle(app.palette(onAccent).color(color)) }
        return style == .caption ? AnyShapeStyle(.secondary) : AnyShapeStyle(.primary)
    }

    private var own: Font {
        var base: Font = switch style {
        case .title: .title3.weight(.semibold)
        case .caption: .footnote
        case .code: .footnote.monospaced()
        default: .body
        }
        if let size = look.size { base = .system(size: UIFontMetrics.default.scaledValue(for: CGFloat(size.floatValue)), design: style == .code ? .monospaced : .default) }
        return look.weight.map { base.weight(.given($0.intValue)) } ?? base
    }
}

private extension Font.Weight {
    /// 100 到 900
    static func given(_ value: Int) -> Font.Weight {
        switch value {
        case ..<150: .ultraLight
        case ..<250: .thin
        case ..<350: .light
        case ..<450: .regular
        case ..<550: .medium
        case ..<650: .semibold
        case ..<750: .bold
        case ..<850: .heavy
        default: .black
        }
    }
}

/// 标题、列表的一项、引用、代码或者普通的一段
private struct ModPassageView: View {
    let passage: ModPassage
    let look: ModWordLook
    let session: ModPageSession
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent

    var body: some View {
        switch passage.kind {
        case .heading: text.modifier(look.with(font: passage.level == 1 ? .title2.weight(.bold) : passage.level == 2 ? .title3.weight(.bold) : .headline)).accessibilityAddTraits(.isHeader)
        case .item:
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(verbatim: passage.marker).modifier(look.with(isQuiet: true))
                text.modifier(look)
            }
            .padding(.leading, CGFloat(passage.level) * 16)
        case .quote: text.modifier(look.with(isQuiet: true)).padding(.leading, 14).overlay(alignment: .leading) { Capsule().fill(.tint).frame(width: 3) }
        case .code: text.modifier(look.with(font: .footnote.monospaced())).modifier(ModCodeBox())
        default: text.modifier(look)
        }
    }

    /// 能点的几截写成只在这里认的链接，点了交给脚本，或者先问过用户再打开网页
    private var text: some View {
        Text(words).environment(\.openURL, OpenURLAction { url in
            guard url.scheme == Self.scheme, let index = Int(url.lastPathComponent), passage.spans.indices.contains(index) else { return .discarded }
            session.act(span: passage.spans[index])
            return .handled
        })
    }

    private static let scheme = "neri-span"

    private var words: AttributedString {
        let palette = app.palette(onAccent)
        return passage.spans.enumerated().reduce(into: AttributedString()) { whole, item in
            let span = item.element
            var piece = AttributedString(span.text), intents: InlinePresentationIntent = []
            if span.isBold { intents.insert(.stronglyEmphasized) }
            if span.isItalic { intents.insert(.emphasized) }
            // 中文没有等宽字体，不垫底色就看不出这几个字是代码
            if span.isCode { intents.insert(.code); piece.backgroundColor = Color(.tertiarySystemFill) }
            if !intents.isEmpty { piece.inlinePresentationIntent = intents }
            if span.isUnderlined { piece.underlineStyle = .single }
            if span.isStruck { piece.strikethroughStyle = .single }
            if span.size > 0 { piece.font = .system(size: UIFontMetrics.default.scaledValue(for: span.size), weight: span.isBold ? .semibold : .regular) }
            if span.press != nil || span.url != nil { piece.link = URL(string: "\(Self.scheme):/\(item.offset)") }
            if let color = span.color { piece.foregroundColor = palette.color(color) }
            whole += piece
        }
    }
}
