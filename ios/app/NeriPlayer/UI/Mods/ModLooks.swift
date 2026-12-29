import NeriCore
import SwiftUI

extension EnvironmentValues {
    /// 左右的边距。装在别的内容块里面时是 0，由外面那一块决定留多少
    @Entry var pageInset: CGFloat = 20
    /// 页面的底色。停在顶上的标题用它盖住下面滚过去的内容
    @Entry var pageSurface = Color(.systemBackground)
}

/// 模组写的颜色现在是什么。名字和安卓上是同一套，换成系统里意思相近的，跟着深浅色变
struct ModPalette {
    let accent: Color
    let onAccent: Color

    func color(_ given: ModsPageColor) -> Color {
        let base = given.argb.map { Self.fixed(UInt32(bitPattern: $0.int32Value)) } ?? role(given.role ?? "")
        return given.alpha == 1 ? base : base.opacity(Double(given.alpha))
    }

    private static func fixed(_ value: UInt32) -> Color {
        func part(_ shift: UInt32) -> Double { Double(value >> shift & 0xFF) / 255 }
        return Color(.sRGB, red: part(16), green: part(8), blue: part(0), opacity: part(24))
    }

    private func role(_ name: String) -> Color {
        switch name {
        case "primary", "inversePrimary", "onPrimaryContainer": accent
        case "onPrimary", "onTertiary": onAccent
        case "primaryContainer": accent.opacity(0.18)
        case "secondary", "onSecondaryContainer": accent.mix(with: .gray, by: 0.5)
        case "secondaryContainer": accent.mix(with: .gray, by: 0.5).opacity(0.18)
        case "tertiary", "onTertiaryContainer": Self.turned(accent)
        case "tertiaryContainer": Self.turned(accent).opacity(0.18)
        case "error", "onErrorContainer": .red
        case "errorContainer": .red.opacity(0.16)
        case "onError", "onSecondary", "white": .white
        case "black": .black
        case "transparent": .clear
        case "background", "surface", "surfaceContainerLowest", "inverseOnSurface": Color(.systemBackground)
        case "surfaceContainerLow", "surfaceContainer": Color(.quaternarySystemFill)
        case "surfaceContainerHigh", "surfaceVariant": Color(.tertiarySystemFill)
        case "surfaceContainerHighest": Color(.secondarySystemFill)
        case "onSurfaceVariant": Color(.secondaryLabel)
        case "outline": Color(.tertiaryLabel)
        case "outlineVariant": Color(.separator)
        default: Color(.label)
        }
    }

    /// 和强调色隔开六分之一圈的另一种颜色，两条线画在一起分得清
    static func turned(_ color: Color) -> Color {
        Color(UIColor { traits in
            var (hue, saturation, brightness, alpha) = (CGFloat(0), CGFloat(0), CGFloat(0), CGFloat(0))
            UIColor(color).resolvedColor(with: traits).getHue(&hue, saturation: &saturation, brightness: &brightness, alpha: &alpha)
            return UIColor(hue: (hue + 1 / 6).truncatingRemainder(dividingBy: 1), saturation: saturation * 0.85, brightness: brightness, alpha: alpha)
        })
    }

    /// 图表没写颜色时依次用的几种
    func ink(_ given: ModsPageColor?, at index: Int) -> Color {
        if let given { return color(given) }
        let base = [accent, Self.turned(accent), accent.mix(with: .gray, by: 0.5), accent.opacity(0.45)][index % 4]
        return index < 4 ? base : base.opacity(0.6)
    }
}

extension AppModel {
    func palette(_ onAccent: Color) -> ModPalette { ModPalette(accent: accentColor, onAccent: onAccent) }
}

/// 四个角各有各的圆角。写到底的按这一块的大小圆成胶囊或者圆
nonisolated struct ModCorners: Shape {
    let radii: [CGFloat]

    init(_ given: [KotlinFloat]) { radii = given.count == 4 ? given.map { CGFloat($0.floatValue) } : [] }

    nonisolated func path(in rect: CGRect) -> Path {
        guard radii.count == 4 else { return Path(rect) }
        let most = min(rect.width, rect.height) / 2, kept = radii.map { min($0, most) }
        return Path(roundedRect: rect, cornerRadii: .init(topLeading: kept[0], bottomLeading: kept[3], bottomTrailing: kept[2], topTrailing: kept[1]), style: kept[0] == most ? .circular : .continuous)
    }
}

/// 一块内容的大小、底色、边框和位置。旋转、缩放、透明和偏移只改怎么画，不挤开旁边的内容
struct ModBoxLook: ViewModifier {
    let style: ModsViewStyle
    /// 上一层让它占满哪几个方向
    var fill: Axis.Set = []
    /// 图片自己先虚化好了，说明文字不跟着糊
    var isBlurred = false
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent
    @Environment(\.self) private var environment

    @ViewBuilder
    func body(content: Content) -> some View {
        if style.isEqual(ModsViewStyle.companion.Plain), fill.isEmpty { content } else { boxed(content) }
    }

    private func boxed(_ content: Content) -> some View {
        let palette = app.palette(onAccent), shape = ModCorners(style.corners), edges = style.padding, blur = isBlurred ? 0 : style.softness, spill = blur * 2
        return ModFrame(width: style.width, height: style.height, ratio: style.ratio.map { CGFloat($0.floatValue) }, fill: fill) {
            content.padding(EdgeInsets(top: CGFloat(edges.top), leading: CGFloat(edges.left), bottom: CGFloat(edges.bottom), trailing: CGFloat(edges.right)))
        }
        .modifier(ModInk(ink: ink(palette)))
        // 虚化时连同底色画大一圈再裁，边上才不会发白
        .padding(spill)
        .background {
            if let gradient = style.gradient { base(shape, blur).fill(gradient.shading(palette)) } else if let color = style.color { base(shape, blur).fill(palette.color(color)) }
        }
        .overlay { if let border = style.border { shape.stroke(palette.color(border.color), lineWidth: CGFloat(border.width) * 2).clipShape(shape).padding(spill).allowsHitTesting(false) } }
        .modifier(ModBlur(radius: blur))
        .padding(-spill)
        .modifier(ModClip(shape: style.corners.isEmpty && blur == 0 ? nil : shape))
        .shadow(color: .black.opacity(style.shadow > 0 ? 0.2 : 0), radius: CGFloat(style.shadow), y: CGFloat(style.shadow) / 2)
        .scaleEffect(CGFloat(style.scale))
        .rotationEffect(.degrees(Double(style.rotate)))
        .offset(x: CGFloat(style.offsetX), y: CGFloat(style.offsetY))
        .opacity(Double(style.alpha))
    }

    private func base(_ shape: ModCorners, _ blur: CGFloat) -> AnyShape { blur == 0 ? AnyShape(shape) : AnyShape(Rectangle()) }

    /// 盖上底色以后上面的字用什么颜色。盖得很淡时透出来的还是页面，字不用变。渐变按中间的颜色决定
    private func ink(_ palette: ModPalette) -> Color? {
        guard let given = style.gradient.map({ $0.colors[$0.colors.count / 2] }) ?? style.color else { return nil }
        if given.role == "primary", given.alpha >= 0.5 { return onAccent }
        let fill = palette.color(given).resolve(in: environment)
        guard fill.opacity >= 0.5 else { return nil }
        return 0.2126 * fill.linearRed + 0.7152 * fill.linearGreen + 0.0722 * fill.linearBlue > 0.45 ? .black : .white
    }
}

private struct ModInk: ViewModifier {
    let ink: Color?
    @ViewBuilder
    func body(content: Content) -> some View { if let ink { content.foregroundStyle(ink) } else { content } }
}

extension ModsViewStyle {
    /// 安卓的虚化半径换算成这里的，两边糊得一样
    var softness: CGFloat { CGFloat(blur) * 0.58 }
}

/// 虚化要先在自己的一层里画完。直接裁的话系统会先裁再虚化，边上就白了一圈
struct ModBlur: ViewModifier {
    let radius: CGFloat
    @ViewBuilder
    func body(content: Content) -> some View { if radius > 0 { content.blur(radius: radius).compositingGroup() } else { content } }
}

private struct ModClip: ViewModifier {
    let shape: ModCorners?
    @ViewBuilder
    func body(content: Content) -> some View { if let shape { content.clipShape(shape) } else { content } }
}

private extension ModsPageGradient {
    /// 顺着角度从一头到另一头，正好盖满这一块
    func shading(_ palette: ModPalette) -> LinearGradient {
        let turn = Double(angle) * .pi / 180, along = CGVector(dx: cos(turn), dy: sin(turn)), reach = (abs(along.dx) + abs(along.dy)) / 2
        return LinearGradient(
            colors: colors.map(palette.color), startPoint: .init(x: 0.5 - along.dx * reach, y: 0.5 - along.dy * reach), endPoint: .init(x: 0.5 + along.dx * reach, y: 0.5 + along.dy * reach)
        )
    }
}

// MARK: 排版

/// 写死的大小、占上一层的多少和宽高比。都没写时由内容决定
nonisolated struct ModFrame: Layout {
    private let fixed: (width: CGFloat?, height: CGFloat?)
    private let part: (width: CGFloat?, height: CGFloat?)
    private let ratio: CGFloat?

    init(width: ModsViewSize?, height: ModsViewSize?, ratio: CGFloat?, fill: Axis.Set) {
        fixed = (width?.dp.map { CGFloat($0.floatValue) }, height?.dp.map { CGFloat($0.floatValue) })
        part = (width?.part.map { CGFloat($0.floatValue) } ?? (fill.contains(.horizontal) ? 1 : nil), height?.part.map { CGFloat($0.floatValue) } ?? (fill.contains(.vertical) ? 1 : nil))
        self.ratio = ratio.flatMap { $0 > 0 ? $0 : nil }
    }

    /// 定下来的边，没定的由内容说了算
    private func sides(_ proposal: ProposedViewSize) -> (width: CGFloat?, height: CGFloat?) {
        func room(_ side: CGFloat?) -> CGFloat? { side.flatMap { $0.isFinite ? $0 : nil } }
        var width = fixed.width ?? part.width.flatMap { part in room(proposal.width).map { $0 * part } }
        var height = fixed.height ?? part.height.flatMap { part in room(proposal.height).map { $0 * part } }
        guard let ratio else { return (width, height) }
        if width == nil, height == nil { width = room(proposal.width) }
        if let width, fixed.height == nil { height = width / ratio } else if let height, width == nil { width = height * ratio }
        return (width, height)
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        let sides = sides(proposal)
        guard let child = subviews.first else { return CGSize(width: sides.width ?? 0, height: sides.height ?? 0) }
        if let width = sides.width, let height = sides.height { return CGSize(width: width, height: height) }
        let own = child.sizeThatFits(.init(width: sides.width ?? proposal.width, height: sides.height ?? proposal.height))
        return CGSize(width: sides.width ?? own.width, height: sides.height ?? own.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        // 和量的时候给同样的地方。只给量出来的大小的话，里面写了百分之几的又会再乘一遍
        let sides = sides(proposal)
        subviews.first?.place(at: bounds.origin, proposal: .init(width: sides.width ?? proposal.width, height: sides.height ?? proposal.height))
    }
}

/// 占剩下的地方的几份
nonisolated struct ModWeight: LayoutValueKey { static let defaultValue: CGFloat? = nil }

nonisolated enum ModAlign: Sendable {
    case start, center, end, stretch

    init(_ given: ModsViewAlign) {
        self = switch given {
        case .center: .center
        case .end: .end
        case .stretch: .stretch
        default: .start
        }
    }

    var vertical: VerticalAlignment { self == .center ? .center : self == .end ? .bottom : .top }

    func offset(_ size: CGFloat, in room: CGFloat) -> CGFloat {
        switch self {
        case .center: (room - size) / 2
        case .end: room - size
        default: 0
        }
    }
}

nonisolated enum ModJustify: Sendable {
    case start, center, end, between, around, evenly

    init(_ given: ModsViewJustify) {
        self = switch given {
        case .center: .center
        case .end: .end
        case .between: .between
        case .around: .around
        case .evenly: .evenly
        default: .start
        }
    }

    /// 第一个从哪里开始、中间隔多少。把多出来的地方分到中间的三种，`gap` 就不算了
    func spread(_ sizes: [CGFloat], gap: CGFloat, in room: CGFloat) -> (start: CGFloat, gap: CGFloat) {
        let count = CGFloat(sizes.count), whole = sizes.reduce(0, +), left = room - whole, rest = left - gap * max(0, count - 1)
        switch self {
        case .start: return (0, gap)
        case .center: return (rest / 2, gap)
        case .end: return (rest, gap)
        case .between: return count > 1 && left > 0 ? (0, left / (count - 1)) : (0, 0)
        case .around: return left > 0 ? (left / count / 2, left / count) : (0, 0)
        case .evenly: return left > 0 ? (left / (count + 1), left / (count + 1)) : (0, 0)
        }
    }
}

/// 排成一行或者一列。写了比例的分剩下的地方，其他的先按自己的大小量
nonisolated struct ModLine: Layout {
    let isRow: Bool
    let gap: CGFloat
    let align: ModAlign
    let justify: ModJustify
    /// 自己的大小已经定下来的方向，占满给它的地方
    let fill: Axis.Set

    private var fillsMain: Bool { fill.contains(isRow ? .horizontal : .vertical) }
    private var fillsCross: Bool { fill.contains(isRow ? .vertical : .horizontal) }
    private func main(_ size: CGSize) -> CGFloat { isRow ? size.width : size.height }
    private func cross(_ size: CGSize) -> CGFloat { isRow ? size.height : size.width }
    private func proposal(_ main: CGFloat?, _ cross: CGFloat?) -> ProposedViewSize { isRow ? .init(width: main, height: cross) : .init(width: cross, height: main) }

    private struct Measured {
        var proposals: [ProposedViewSize]
        var sizes: [CGSize]
        var main: CGFloat
        var cross: CGFloat
    }

    private func measure(_ given: ProposedViewSize, _ subviews: Subviews) -> Measured {
        func room(_ side: CGFloat?) -> CGFloat? { side.flatMap { $0.isFinite ? $0 : nil } }
        let limit = room(isRow ? given.width : given.height), across = room(isRow ? given.height : given.width)
        // 高度由内容决定的一列没有“剩下的”可分，比例写了也不算
        let shares = subviews.map { limit != nil && (isRow || fillsMain) ? $0[ModWeight.self] : nil }
        var left = limit.map { $0 - gap * CGFloat(max(0, subviews.count - 1)) }
        var proposals = Array(repeating: ProposedViewSize.unspecified, count: subviews.count), sizes = Array(repeating: CGSize.zero, count: subviews.count)
        for index in subviews.indices where shares[index] == nil {
            proposals[index] = proposal(isRow || fillsMain ? left.map { max(0, $0) } : nil, across)
            sizes[index] = subviews[index].sizeThatFits(proposals[index])
            left = left.map { $0 - main(sizes[index]) }
        }
        let whole = shares.reduce(0) { $0 + ($1 ?? 0) }
        for index in subviews.indices {
            guard let share = shares[index], let left else { continue }
            let own = max(0, left) * share / max(whole, .leastNonzeroMagnitude)
            proposals[index] = proposal(own, across)
            let size = subviews[index].sizeThatFits(proposals[index])
            sizes[index] = isRow ? CGSize(width: own, height: size.height) : CGSize(width: size.width, height: own)
        }
        let widest = fillsCross ? across ?? sizes.map(cross).max() ?? 0 : sizes.map(cross).max() ?? 0
        if align == .stretch {
            for index in subviews.indices {
                // 只改横着的那一边，另一边还是照原来给的算。给量好的大小，写了百分之几的会再乘一遍
                proposals[index] = proposal(shares[index] != nil ? main(sizes[index]) : isRow ? proposals[index].width : proposals[index].height, widest)
                let size = subviews[index].sizeThatFits(proposals[index])
                sizes[index] = isRow ? CGSize(width: sizes[index].width, height: size.height) : CGSize(width: size.width, height: shares[index] == nil ? size.height : sizes[index].height)
            }
        }
        let natural = sizes.map(main).reduce(0, +) + gap * CGFloat(max(0, subviews.count - 1))
        return Measured(proposals: proposals, sizes: sizes, main: fillsMain ? limit ?? natural : natural, cross: widest)
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        let measured = measure(proposal, subviews)
        return isRow ? CGSize(width: measured.main, height: measured.cross) : CGSize(width: measured.cross, height: measured.main)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        let measured = measure(.init(width: proposal.width.flatMap { $0.isFinite ? $0 : nil } ?? bounds.width, height: isRow ? proposal.height : fillsMain ? bounds.height : nil), subviews)
        let spread = justify.spread(measured.sizes.map(main), gap: gap, in: isRow ? bounds.width : bounds.height)
        var at = spread.start
        for index in subviews.indices {
            let size = measured.sizes[index], side = align.offset(cross(size), in: isRow ? bounds.height : bounds.width)
            let origin = isRow ? CGPoint(x: bounds.minX + at, y: bounds.minY + side) : CGPoint(x: bounds.minX + side, y: bounds.minY + at)
            subviews[index].place(at: origin, proposal: measured.proposals[index])
            at += main(size) + spread.gap
        }
    }
}

/// 一行放不下就换行，每一行各自按 `justify` 排开
nonisolated struct ModFlow: Layout {
    let gap: CGFloat
    let justify: ModJustify
    let fillsWidth: Bool

    /// 每行放哪几个。量的时候给的宽度，和摆的时候按最长一行收窄的宽度，加减顺序不同会差一点点小数，要留出余量，否则摆的时候会多折一行
    static func rows(_ widths: [CGFloat], in limit: CGFloat, gap: CGFloat) -> [[Int]] {
        var rows: [[Int]] = [], used: CGFloat = 0
        for (index, width) in widths.enumerated() {
            if rows.isEmpty || used + gap + width > limit + 0.5 {
                rows.append([index])
                used = width
            } else {
                rows[rows.count - 1].append(index)
                used += gap + width
            }
        }
        return rows
    }

    private func lines(_ width: CGFloat, _ subviews: Subviews) -> [[(index: Int, size: CGSize)]] {
        let sizes = subviews.map { $0.sizeThatFits(.init(width: width.isFinite ? width : nil, height: nil)) }
        return Self.rows(sizes.map(\.width), in: width, gap: gap).map { row in row.map { ($0, sizes[$0]) } }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        let limit = proposal.width ?? .infinity, lines = lines(limit, subviews)
        let width = lines.map { $0.reduce(-gap) { $0 + $1.size.width + gap } }.max() ?? 0
        let height = lines.reduce(-gap) { $0 + ($1.map(\.size.height).max() ?? 0) + gap }
        return CGSize(width: fillsWidth && limit.isFinite ? limit : width, height: max(0, height))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        let limit = proposal.width.flatMap { $0.isFinite ? $0 : nil } ?? bounds.width
        var y = bounds.minY
        for line in lines(limit, subviews) {
            let spread = justify.spread(line.map(\.size.width), gap: gap, in: bounds.width)
            var x = bounds.minX + spread.start
            for item in line {
                subviews[item.index].place(at: CGPoint(x: x, y: y), proposal: .init(width: limit, height: nil))
                x += item.size.width + spread.gap
            }
            y += (line.map(\.size.height).max() ?? 0) + gap
        }
    }
}

/// 叠在一起。`align` 管左右，`justify` 管上下
nonisolated struct ModPile: Layout {
    let align: ModAlign
    let justify: ModJustify
    let fill: Axis.Set

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        let sizes = subviews.map { $0.sizeThatFits(proposal) }
        func side(_ given: CGFloat?, _ fills: Bool, _ own: CGFloat) -> CGFloat { if fills, let given, given.isFinite { given } else { own } }
        return CGSize(
            width: side(proposal.width, fill.contains(.horizontal), sizes.map(\.width).max() ?? 0),
            height: side(proposal.height, fill.contains(.vertical), sizes.map(\.height).max() ?? 0)
        )
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        for child in subviews {
            let given = ProposedViewSize(
                width: proposal.width.flatMap { $0.isFinite ? $0 : nil } ?? bounds.width, height: fill.contains(.vertical) ? bounds.height : proposal.height
            )
            let size = child.sizeThatFits(given)
            let down: CGFloat = switch justify {
            case .start: 0
            case .end: bounds.height - size.height
            default: (bounds.height - size.height) / 2
            }
            child.place(at: CGPoint(x: bounds.minX + align.offset(size.width, in: bounds.width), y: bounds.minY + down), proposal: given)
        }
    }
}

/// 一格一格排开，每格一样宽。[columns] 为 0 时按 [minWidth] 算放得下几列
nonisolated struct ModGridLines: Layout {
    let columns: Int
    let minWidth: CGFloat
    let gap: CGFloat

    static func count(_ columns: Int, minWidth: CGFloat, gap: CGFloat, in width: CGFloat) -> Int {
        columns > 0 ? columns : min(8, max(1, Int((width + gap) / max(1, minWidth + gap))))
    }

    private func arrange(_ width: CGFloat, _ subviews: Subviews) -> (side: CGFloat, count: Int, heights: [CGFloat]) {
        let count = Self.count(columns, minWidth: minWidth, gap: gap, in: width), side = max(0, (width - gap * CGFloat(count - 1)) / CGFloat(count))
        let sizes = subviews.map { $0.sizeThatFits(.init(width: side, height: nil)).height }
        return (side, count, stride(from: 0, to: sizes.count, by: count).map { sizes[$0..<min($0 + count, sizes.count)].max() ?? 0 })
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        let width = proposal.width.flatMap { $0.isFinite ? $0 : nil } ?? 320, heights = arrange(width, subviews).heights
        return CGSize(width: width, height: heights.reduce(0, +) + gap * CGFloat(max(0, heights.count - 1)))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        let made = arrange(bounds.width, subviews)
        var y = bounds.minY
        for (line, height) in made.heights.enumerated() {
            for column in 0..<made.count where line * made.count + column < subviews.count {
                subviews[line * made.count + column].place(at: CGPoint(x: bounds.minX + CGFloat(column) * (made.side + gap), y: y), proposal: .init(width: made.side, height: nil))
            }
            y += height + gap
        }
    }
}
