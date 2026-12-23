import NeriCore
import SwiftUI

/// 解析好的图标，路径只解析一次。任何一层写错就整个不用
struct ModArt: Equatable {
    struct Layer: Equatable {
        let path: Path
        let color: Color?
        let line: CGFloat?
        let opacity: Double
        let isEvenOdd: Bool
    }

    let layers: [Layer]

    init?(_ shapes: [ModShape]) {
        guard (1...64).contains(shapes.count) else { return nil }
        var layers: [Layer] = []
        for shape in shapes {
            guard let path = VectorPath.parse(shape.path) else { return nil }
            let color = shape.color.map { Color(modHex: $0) }
            if let color, color == nil { return nil }
            let place = CGAffineTransform(translationX: shape.x, y: shape.y).rotated(by: shape.rotate * .pi / 180).scaledBy(x: shape.scale, y: shape.scale)
            layers.append(Layer(
                path: path.applying(place), color: color ?? nil, line: shape.stroke > 0 ? min(24, shape.stroke) * abs(shape.scale) : nil,
                opacity: min(1, max(0, shape.alpha)), isEvenOdd: shape.isEvenOdd
            ))
        }
        self.layers = layers
    }

    /// 导航栏只收图片。都没有指定颜色时，跟着选中与否变色；有的指定、有的没指定时，没指定的跟着深浅色走
    func image(size: CGFloat) -> UIImage {
        guard layers.contains(where: { $0.color != nil }) else { return draw(size: size, ink: .black).withRenderingMode(.alwaysTemplate) }
        let light = draw(size: size, ink: .black).withRenderingMode(.alwaysOriginal)
        guard layers.contains(where: { $0.color == nil }) else { return light }
        let both = UIImageAsset()
        // 屏幕倍数也要写上，不写会按一倍算，图标变得很大
        func traits(_ style: UIUserInterfaceStyle) -> UITraitCollection {
            UITraitCollection {
                $0.userInterfaceStyle = style
                $0.displayScale = light.scale
            }
        }
        both.register(light, with: traits(.light))
        both.register(draw(size: size, ink: .white).withRenderingMode(.alwaysOriginal), with: traits(.dark))
        return both.image(with: traits(UITraitCollection.current.userInterfaceStyle))
    }

    private func draw(size: CGFloat, ink: Color) -> UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: size, height: size)).image { renderer in
            let context = renderer.cgContext
            context.scaleBy(x: size / 24, y: size / 24)
            for layer in layers {
                context.setAlpha(layer.opacity)
                context.addPath(layer.path.cgPath)
                let color = UIColor(layer.color ?? ink).cgColor
                if let line = layer.line {
                    context.setStrokeColor(color)
                    context.setLineWidth(line)
                    context.setLineCap(.round)
                    context.setLineJoin(.round)
                    context.strokePath()
                } else {
                    context.setFillColor(color)
                    context.fillPath(using: layer.isEvenOdd ? .evenOdd : .winding)
                }
            }
        }
    }
}

extension Color {
    /// 只认 `#RRGGBB`
    init?(modHex text: String) {
        let digits = text.hasPrefix("#") ? text.dropFirst() : text[...]
        guard digits.count == 6, let value = UInt32(digits, radix: 16) else { return nil }
        self.init(.sRGB, red: Double(value >> 16) / 255, green: Double(value >> 8 & 0xFF) / 255, blue: Double(value & 0xFF) / 255)
    }
}

extension ToolbarContent {
    /// 只是装饰，不要系统给按钮垫的那层玻璃
    @ToolbarContentBuilder
    func plainBackground() -> some ToolbarContent {
        if #available(iOS 26, *) { sharedBackgroundVisibility(.hidden) } else { self }
    }
}

struct ModGlyph: View {
    let art: ModArt
    let size: CGFloat

    var body: some View {
        Canvas { context, area in
            context.scaleBy(x: area.width / 24, y: area.height / 24)
            for layer in art.layers {
                var layerContext = context
                layerContext.opacity = layer.opacity
                let shading = layer.color.map { GraphicsContext.Shading.color($0) } ?? .foreground
                if let line = layer.line {
                    layerContext.stroke(layer.path, with: shading, style: StrokeStyle(lineWidth: line, lineCap: .round, lineJoin: .round))
                } else {
                    layerContext.fill(layer.path, with: shading, style: FillStyle(eoFill: layer.isEvenOdd))
                }
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

/// 代表一个模组的小方块。颜色只取色相，深浅跟着主题走，和其他模组放在一起才整齐
struct ModTile: View {
    let look: ModLook
    var size: CGFloat = 40
    /// 当封面用时按封面的大小和圆角铺满，不写就是一个小方块
    var frame: CGSize?
    var cornerRadius: CGFloat?
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let isDark = scheme == .dark, box = frame ?? CGSize(width: size, height: size)
        RoundedRectangle(cornerRadius: cornerRadius ?? size * 0.26, style: .continuous)
            .fill(Color(hue: look.hue, softness: isDark ? 0.36 : 0.52, lightness: isDark ? 0.27 : 0.86))
            .overlay {
                Group {
                    if let art = ModArt(look.shapes) {
                        ModGlyph(art: art, size: size * 0.58)
                    } else {
                        Text(verbatim: look.initial).font(.system(size: size * 0.44, weight: .semibold))
                    }
                }
                .foregroundStyle(Color(hue: look.hue, softness: isDark ? 0.60 : 0.58, lightness: isDark ? 0.84 : 0.28))
            }
            .frame(width: box.width, height: box.height)
            .accessibilityHidden(true)
    }
}

private extension Color {
    /// 按色相、饱和度和明度取色，和安卓的 HSL 一样
    init(hue: Double, softness: Double, lightness: Double) {
        let brightness = lightness + softness * min(lightness, 1 - lightness)
        self.init(hue: hue / 360, saturation: brightness > 0 ? 2 * (1 - lightness / brightness) : 0, brightness: brightness)
    }
}

extension ModInfo {
    /// 作者和版本。都没写时用标识
    var byline: String {
        let parts = [author, version].filter { !$0.isEmpty }
        return parts.isEmpty ? id : parts.joined(separator: " · ")
    }

    var capabilities: [ModRightText] { rights.filter(\.isGranted).compactMap { ModRightText(rawValue: $0.id) }.filter(\.isCapability) }
}

/// 一行一个模组：点左边看详情，右边直接开关
extension ModInfo {
    /// 它带来的功能在 iOS 上一样也没接好，打开也不会有任何变化
    var isIdleHere: Bool {
        let gifts = rights.filter { ModRightText(rawValue: $0.id)?.isCapability == true }
        return !gifts.isEmpty && gifts.allSatisfy(\.isUnsupported)
    }
}

struct ModRow: View {
    let mod: ModInfo
    @Environment(AppModel.self) private var app

    var body: some View {
        HStack(spacing: 12) {
            NavigationLink(value: Route.mod(mod.id)) {
                HStack(spacing: 12) {
                    ModTile(look: mod.look)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(verbatim: mod.name)
                        if mod.haltReason != nil {
                            Text("多次出错，已自动停用").font(.footnote).foregroundStyle(.red)
                        } else if mod.isIdleHere {
                            Text("它只能调手机的音量，iOS 不让应用这么做").font(.footnote).foregroundStyle(.secondary)
                        } else {
                            Text(verbatim: mod.isBundled ? mod.summary : mod.byline).font(.footnote).foregroundStyle(.secondary).lineLimit(2)
                        }
                        if !mod.isBundled, !mod.isScript, !mod.capabilities.isEmpty { capabilities }
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(.rect)
            }
            .navigationLinkIndicatorVisibility(.hidden)
            Toggle(isOn: .init(get: { mod.isOn }, set: { app.mods.setOn(mod, $0) })) { Text(verbatim: mod.name) }
                .labelsHidden()
                // 已经开着的仍然可以关掉
                .disabled(mod.isIdleHere && !mod.isOn)
        }
    }

    private var capabilities: some View {
        HStack(spacing: 8) {
            ForEach(mod.capabilities, id: \.self) { right in
                Image(systemName: right.symbol).accessibilityLabel(Text(right.title))
            }
        }
        .font(.caption)
        .foregroundStyle(mod.isRunning ? .secondary : .tertiary)
        .padding(.top, 1)
    }
}

/// 模组声明的设置项，控件由应用来画。[submit] 在离开输入框、松开滑块时才调用，不必每动一下就叫醒模组
struct ModFieldRow: View {
    let field: ModField
    var isLive = false
    let onText: (String) -> Void
    let onSwitch: (Bool) -> Void
    let onNumber: (Double) -> Void
    var onPress: () -> Void = {}
    @State private var text = ""
    @State private var number = 0.0
    @State private var isOn = false
    @FocusState private var isFocused: Bool

    var body: some View {
        content
            .onChange(of: field, initial: true) { _, field in
                if !isFocused { text = field.text }
                number = field.number
                isOn = field.isOn
            }
    }

    @ViewBuilder
    private var content: some View {
        switch field.kind {
        case .toggle: Toggle(isOn: .init(get: { isOn }, set: { isOn = $0; onSwitch($0) })) { label }
        case .select:
            Picker(selection: .init(get: { text }, set: { text = $0; onText($0) })) {
                ForEach(field.options, id: \.value) { Text(verbatim: $0.title).tag($0.value) }
            } label: { label }
        case .slider:
            VStack(alignment: .leading, spacing: 6) {
                HStack(alignment: .firstTextBaseline) {
                    label
                    Spacer()
                    Text(number, format: .number.precision(.fractionLength(0...3))).font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
                }
                Slider(value: $number, in: field.min...max(field.max, field.min + .leastNonzeroMagnitude)) { editing in
                    if !editing { onNumber(number) }
                }
                .accessibilityLabel(Text(verbatim: field.title))
            }
            .onChange(of: number) { if isLive { onNumber(number) } }
        case .text:
            VStack(alignment: .leading, spacing: 6) {
                label
                TextField(text: $text) { Text(verbatim: field.title) }
                    // 弹窗里要像已经填好的内容，灰色的会被当成提示
                    .foregroundStyle(isLive ? .primary : .secondary)
                    .focused($isFocused)
                    .submitLabel(.done)
                    .onChange(of: text) { if isLive { onText(text) } }
                    .onChange(of: isFocused) { if !isFocused, !isLive, text != field.text { onText(text) } }
            }
        default:
            Button {
                // 文本框离开时才保存，按钮要用到刚填的内容，先让它存好
                isFocused = false
                onPress()
            } label: { label }
        }
    }

    private var label: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(verbatim: field.title)
            if !field.detail.isEmpty { Text(verbatim: field.detail).font(.footnote).foregroundStyle(.secondary) }
        }
    }
}

/// 一组权限的开关。[isOn] 的写入由外面决定是马上生效还是先记着
struct ModRightRows: View {
    let rights: [ModRight]
    let hosts: [String]
    let isOn: (ModRight) -> Binding<Bool>

    var body: some View {
        ForEach(rights, id: \.id) { right in
            if let text = ModRightText(rawValue: right.id) {
                Toggle(isOn: isOn(right)) {
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        Image(systemName: text.symbol).foregroundStyle(right.isRisky ? AnyShapeStyle(.orange) : AnyShapeStyle(.tint)).frame(width: 26)
                        VStack(alignment: .leading, spacing: 3) {
                            HStack(spacing: 6) {
                                Text(text.title)
                                if right.isNew { Text("新增").font(.caption2.weight(.semibold)).foregroundStyle(.white).padding(.horizontal, 6).padding(.vertical, 2).background(.orange, in: .capsule) }
                            }
                            Text(text.detail(hosts: hosts)).font(.footnote).foregroundStyle(.secondary)
                            if text == .network { sites }
                        }
                    }
                }
                .disabled(right.isUnsupported)
            }
        }
    }

    /// 用户据此判断请求会发到哪里
    @ViewBuilder
    private var sites: some View {
        if hosts.contains("*") {
            Text("可以访问任意网址").font(.footnote.weight(.medium)).foregroundStyle(.orange)
        } else if !hosts.isEmpty {
            Text(verbatim: hosts.joined(separator: "\n")).font(.footnote.monospaced())
        }
    }
}

/// 模组加到歌曲菜单里的操作，排在最后，和应用自己的分开
struct ModMenuSection: View {
    let song: Song
    @Environment(AppModel.self) private var app

    var body: some View {
        if app.mods.hasMenu {
            Section {
                ForEach(app.mods.core.menu(song: song), id: \.self) { entry in
                    Button { app.mods.core.runMenu(entry: entry, song: song) } label: { Label { Text(verbatim: entry.title) } icon: { Image(systemName: "puzzlepiece.extension") } }
                }
            }
        }
    }
}
