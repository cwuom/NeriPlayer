import CoreImage.CIFilterBuiltins
import UIKit

/// 把几句歌词画成一张图。预览和导出走同一套，看到什么就存成什么
nonisolated struct LyricCardRenderer: Sendable {
    let content: LyricCardContent
    let style: LyricCardStyle
    let cover: UIImage?
    /// 从封面取的主色
    let seed: CardColor

    struct Output: Sendable {
        var image: UIImage
        /// 选的比例放不下，图片加长了
        var isGrown: Bool
    }

    static let width: CGFloat = 1080
    private static let margin: CGFloat = 88

    /// 歌词在版式里的位置：上面和下面各留多少，有富余时靠上还是居中
    private struct Plan {
        var top: CGFloat
        var below: CGFloat
        var left: CGFloat
        var size: CGFloat
        var ink: CardColor
        var minHeight: CGFloat = 0
        var gravity: CGFloat = 0.5
        var art: CGRect?
    }

    private struct Block {
        var parts: [(text: NSAttributedString, top: CGFloat, height: CGFloat)]
        var height: CGFloat
        var scale: CGFloat
        var fits: Bool
    }

    @concurrent
    func render(pixels: CGFloat) async -> Output {
        let fixed = style.ratio.heightPerWidth.map { $0 * Self.width }
        // 放不下时先把图片缩小，再缩小文字，最后才加长
        var choice = arrange(fixed, artScale: 1)
        if fixed != nil, choice.plan.art != nil {
            for scale in [0.8, 0.6, 0.42] as [CGFloat] where !choice.block.fits || choice.block.scale < 0.78 { choice = arrange(fixed, artScale: scale) }
        }
        let isGrown = fixed != nil && !choice.block.fits
        if isGrown { choice = arrange(nil, artScale: 1) }
        let (plan, block) = choice
        let height = isGrown || fixed == nil ? max(plan.minHeight, fixed ?? 0, plan.top + block.height + plan.below) : fixed!
        let spare = max(0, height - plan.top - plan.below - block.height)
        let backdrop = style.theme == .cover ? blurredCover(CGSize(width: Self.width, height: height)) : nil

        let format = UIGraphicsImageRendererFormat()
        format.scale = pixels / Self.width
        format.opaque = true
        let image = UIGraphicsImageRenderer(size: CGSize(width: Self.width, height: height.rounded()), format: format).image { context in
            draw(context.cgContext, height: height, plan: plan, backdrop: backdrop)
            for part in block.parts {
                part.text.draw(with: CGRect(x: plan.left, y: plan.top + spare * plan.gravity + part.top, width: Self.width - plan.left * 2, height: part.height + 8), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
            }
        }
        return Output(image: image, isGrown: isGrown)
    }

    // MARK: 排版

    private func arrange(_ fixed: CGFloat?, artScale: CGFloat) -> (plan: Plan, block: Block) {
        let plan = plan(fixed, artScale)
        let room = (fixed ?? Self.width * 14) - plan.top - plan.below
        let wanted = plan.size * style.textScale
        var size = wanted
        while true {
            let block = stack(size: size, wanted: wanted, plan: plan)
            if block.height <= room { return (plan, block) }
            size *= 0.93
            if size < 34 {
                var last = block
                last.fits = false
                return (plan, last)
            }
        }
    }

    private func stack(size: CGFloat, wanted: CGFloat, plan: Plan) -> Block {
        var parts: [(text: NSAttributedString, top: CGFloat, height: CGFloat)] = []
        var top: CGFloat = 0
        func add(_ text: String, _ size: CGFloat, _ alpha: CGFloat) {
            let paragraph = NSMutableParagraphStyle()
            paragraph.alignment = style.isCentered ? .center : .natural
            paragraph.lineHeightMultiple = 1.1
            paragraph.lineBreakStrategy = .pushOut
            let string = NSAttributedString(string: text, attributes: [.font: font(size, .semibold), .foregroundColor: plan.ink.ui(alpha), .paragraphStyle: paragraph])
            let height = string.boundingRect(with: CGSize(width: Self.width - plan.left * 2, height: .greatestFiniteMagnitude), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil).height.rounded(.up)
            parts.append((string, top, height))
            top += height
        }
        for (index, line) in content.lines.enumerated() {
            if index > 0 { top += size * 0.52 }
            add(line.text, size, 1)
            if style.showsTranslation, let translation = line.translation, !translation.isEmpty {
                top += size * 0.14
                add(translation, max(size * 0.56, min(23, size)), 0.72)
            }
        }
        return Block(parts: parts, height: top, scale: size / wanted, fits: true)
    }

    private func font(_ size: CGFloat, _ weight: UIFont.Weight, serif: Bool? = nil) -> UIFont {
        let base = UIFont.systemFont(ofSize: size, weight: weight)
        guard serif ?? style.isSerif, let descriptor = base.fontDescriptor.withDesign(.serif) else { return base }
        // 系统的衬线体没有汉字，补上宋体，英文和中文才是同一种味道
        let chinese = UIFontDescriptor(name: "STSongti-SC-\(weight.rawValue >= UIFont.Weight.semibold.rawValue ? "Bold" : "Regular")", size: size)
        return UIFont(descriptor: descriptor.addingAttributes([.cascadeList: [chinese]]), size: size)
    }

    private var custom: CardColor? { style.color.map(CardColor.init(hex:)) }
    private var accent: CardColor { custom ?? seed }

    private var background: CardColor {
        if let custom { return custom }
        return switch style.theme {
        case .cover: seed.toned(0.2, 0.25...0.6)
        case .poster: seed.toned(0.17, 0.25...0.6)
        case .instant: seed.toned(0.8, 0.18...0.42)
        case .vinyl: seed.toned(0.2, 0.22...0.5)
        case .letter: CardColor(red: 0.969, green: 0.953, blue: 0.918)
        case .solid: seed.toned(0.4, 0.32...0.68)
        case .ticket: seed.toned(0.46, 0.26...0.5)
        }
    }

    private static let paperInk = CardColor(red: 0.155, green: 0.15, blue: 0.17)

    private func plan(_ fixed: CGFloat?, _ artScale: CGFloat) -> Plan {
        let song = style.showsSong, brand = style.showsBrand, margin = Self.margin, limit = fixed ?? .greatestFiniteMagnitude
        switch style.theme {
        case .cover:
            return Plan(top: 132, below: song ? margin + 208 : brand ? margin + 110 : 132, left: margin, size: 68, ink: .white, minHeight: Self.width)
        case .poster:
            let height = min(Self.width, limit * 0.58) * artScale
            return Plan(top: height - 72, below: song ? margin + 176 : brand ? margin + 90 : 112, left: margin, size: 62, ink: background.ink, gravity: 0.4, art: CGRect(x: 0, y: 0, width: Self.width, height: height))
        case .instant:
            let side = Self.width - 272
            let photo = CGRect(x: 136, y: 140, width: side, height: min(side, limit * 0.44) * artScale)
            return Plan(top: photo.maxY + 58, below: (brand ? 128 : 96) + (song ? 138 : 64), left: 148, size: 50, ink: Self.paperInk, art: photo)
        case .vinyl:
            let size = min(600, limit * 0.42) * artScale
            let sleeve = CGRect(x: (Self.width - size * 1.4) / 2, y: 124, width: size, height: size)
            return Plan(top: sleeve.maxY + 92 * max(0.6, artScale), below: 84 + (song ? 168 : 0) + (brand ? 74 : 0), left: margin, size: 56, ink: background.ink, art: sleeve)
        case .letter:
            return Plan(top: 292, below: 118 + (brand ? 66 : 0) + (song ? 238 : 40), left: 148, size: 54, ink: background.ink, minHeight: Self.width)
        case .solid:
            return Plan(top: song ? margin + 192 : 124, below: brand ? margin + 92 : 124, left: margin, size: 82, ink: background.ink, minHeight: 900, gravity: 0.4)
        case .ticket:
            let art = CGRect(x: 76, y: 84, width: Self.width - 152, height: min(470, limit * 0.32) * artScale)
            let gap = 68 * max(0.7, artScale)
            return Plan(top: art.maxY + gap, below: 84 + 208 + gap, left: 140, size: 54, ink: Self.paperInk, art: art)
        }
    }

    // MARK: 画版式

    private func draw(_ context: CGContext, height: CGFloat, plan: Plan, backdrop: CGImage?) {
        let full = CGRect(x: 0, y: 0, width: Self.width, height: height), margin = Self.margin, ink = background.ink
        background.ui().setFill()
        context.fill(full)
        switch style.theme {
        case .cover:
            if let backdrop {
                UIImage(cgImage: backdrop).draw(in: full)
                custom.map { fill(context, full, $0.ui(0.55)) }
                let brightness = custom.map { average(backdrop) * 0.45 + $0.brightness * 0.55 } ?? average(backdrop)
                // 封面越亮，盖上去的深色越厚，否则白底封面会变成一片灰
                fill(context, full, accent.toned(0.2, 0.25...0.6).ui(min(1, max(0, (brightness - 0.36) / 0.5)) * 0.74))
            } else {
                gradient(context, full, [accent.toned(0.46, 0.3...0.65).ui(), accent.toned(0.2, 0.3...0.65).ui()])
            }
            gradient(context, full, [UIColor(white: 0, alpha: 0.3), UIColor(white: 0, alpha: 0.34), UIColor(white: 0, alpha: 0.62)], [0, 0.55, 1])
            if style.showsSong {
                let thumb = CGRect(x: margin, y: height - margin - 116, width: 116, height: 116)
                artwork(context, thumb, radius: 22)
                song(at: CGPoint(x: thumb.maxX + 30, y: thumb.midY - 52), width: Self.width - margin * 2 - 146 - (style.showsBrand ? 230 : 0), ink: .white, size: 40)
                brand(CGPoint(x: Self.width - margin, y: thumb.midY), ink: .white, align: .right)
            } else {
                brand(CGPoint(x: margin, y: height - margin), ink: .white, align: .left)
            }
        case .poster:
            if let art = plan.art {
                artwork(context, art, radius: 0)
                gradient(context, CGRect(x: 0, y: art.height * 0.56, width: Self.width, height: art.height * 0.44 + 1), [background.ui(0), background.ui(0.66), background.ui()], [0, 0.6, 1])
            }
            if style.showsSong {
                song(at: CGPoint(x: margin, y: height - margin - 104), width: Self.width - margin * 2 - (style.showsBrand ? 230 : 0), ink: ink, size: 40)
                brand(CGPoint(x: Self.width - margin, y: height - margin - 52), ink: ink, align: .right)
            } else {
                brand(CGPoint(x: margin, y: height - margin), ink: ink, align: .left)
            }
        case .instant:
            let paper = CGRect(x: 92, y: 96, width: Self.width - 184, height: height - 96 - (style.showsBrand ? 128 : 96))
            raised(context, UIBezierPath(roundedRect: paper, cornerRadius: 10), CardColor(red: 0.992, green: 0.988, blue: 0.976), blur: 46, drop: 20, shade: 0.24)
            plan.art.map { artwork(context, $0, radius: 4) }
            if style.showsSong {
                line([content.title, content.artist].filter { !$0.isEmpty }.joined(separator: " · "), in: CGRect(x: paper.minX + 44, y: paper.maxY - 88, width: paper.width - 88, height: 44), font: font(30, .regular), color: Self.paperInk.ui(0.56), align: .center)
            }
            brand(CGPoint(x: Self.width / 2, y: height - 64), ink: ink, align: .center)
        case .vinyl:
            gradient(context, full, [UIColor(white: 1, alpha: 0.09), UIColor(white: 1, alpha: 0)], [0, 0.6])
            if let sleeve = plan.art {
                let radius = sleeve.width * 0.47
                disc(context, center: CGPoint(x: sleeve.maxX + sleeve.width * 0.4 - radius, y: sleeve.midY), radius: radius)
                raised(context, UIBezierPath(roundedRect: sleeve, cornerRadius: 14), background, blur: 40, drop: 14, shade: 0.42)
                artwork(context, sleeve, radius: 14)
            }
            var bottom = height - 84
            if style.showsBrand {
                brand(CGPoint(x: Self.width / 2, y: bottom - 14), ink: ink, align: .center)
                bottom -= 74
            }
            if style.showsSong { song(at: CGPoint(x: margin, y: bottom - 100), width: Self.width - margin * 2, ink: ink, size: 38, align: .center) }
        case .letter:
            for (inset, stroke, alpha) in [(46, 2.4, 0.3), (58, 1.2, 0.2)] as [(CGFloat, CGFloat, CGFloat)] {
                context.setStrokeColor(ink.ui(alpha).cgColor)
                context.stroke(full.insetBy(dx: inset, dy: inset), width: stroke)
            }
            let quote = custom == nil ? seed.toned(0.42, 0.3...0.6) : ink
            line("“", in: CGRect(x: 0, y: 104, width: Self.width, height: 230), font: font(190, .bold, serif: true), color: quote.ui(0.85), align: .center)
            var bottom = height - 118
            if style.showsBrand {
                brand(CGPoint(x: Self.width / 2, y: bottom - 10), ink: ink, align: .center)
                bottom -= 66
            }
            if style.showsSong {
                song(at: CGPoint(x: 150, y: bottom - 92), width: Self.width - 300, ink: ink, size: 34, align: .center, serif: true)
                fill(context, CGRect(x: Self.width / 2 - 34, y: bottom - 140, width: 68, height: 2.5), ink.ui(0.45))
            }
        case .solid:
            if style.showsSong {
                artwork(context, CGRect(x: margin, y: margin, width: 108, height: 108), radius: 20)
                song(at: CGPoint(x: margin + 136, y: margin + 4), width: Self.width - margin * 2 - 136, ink: ink, size: 38)
            }
            brand(CGPoint(x: margin, y: height - margin), ink: ink, align: .left)
        case .ticket:
            ticket(context, height: height, plan: plan)
        }
    }

    private func ticket(_ context: CGContext, height: CGFloat, plan: Plan) {
        let area = CGRect(x: 76, y: 84, width: Self.width - 152, height: height - 168), tear = area.maxY - 208, notch: CGFloat = 27
        // 从左上角顺时针画一圈，两侧在撕口处各咬掉半个圆
        let shape = UIBezierPath()
        shape.move(to: CGPoint(x: area.minX, y: area.minY + 40))
        shape.addArc(withCenter: CGPoint(x: area.minX + 40, y: area.minY + 40), radius: 40, startAngle: .pi, endAngle: .pi * 1.5, clockwise: true)
        shape.addArc(withCenter: CGPoint(x: area.maxX - 40, y: area.minY + 40), radius: 40, startAngle: .pi * 1.5, endAngle: 0, clockwise: true)
        shape.addArc(withCenter: CGPoint(x: area.maxX, y: tear), radius: notch, startAngle: .pi * 1.5, endAngle: .pi / 2, clockwise: false)
        shape.addArc(withCenter: CGPoint(x: area.maxX - 40, y: area.maxY - 40), radius: 40, startAngle: 0, endAngle: .pi / 2, clockwise: true)
        shape.addArc(withCenter: CGPoint(x: area.minX + 40, y: area.maxY - 40), radius: 40, startAngle: .pi / 2, endAngle: .pi, clockwise: true)
        shape.addArc(withCenter: CGPoint(x: area.minX, y: tear), radius: notch, startAngle: .pi / 2, endAngle: -.pi / 2, clockwise: false)
        shape.close()
        raised(context, shape, CardColor(red: 0.988, green: 0.98, blue: 0.96), blur: 40, drop: 18, shade: 0.24)
        context.saveGState()
        shape.addClip()
        plan.art.map { artwork(context, $0, radius: 0) }
        context.restoreGState()
        let ink = Self.paperInk
        context.saveGState()
        context.setStrokeColor(ink.ui(0.26).cgColor)
        context.setLineWidth(3)
        context.setLineCap(.round)
        context.setLineDash(phase: 0, lengths: [12, 14])
        context.strokeLineSegments(between: [CGPoint(x: area.minX + notch + 18, y: tear), CGPoint(x: area.maxX - notch - 18, y: tear)])
        context.restoreGState()
        // 条码只是装饰，但同一首歌每次都是同样的条纹
        let code = CGRect(x: style.showsSong ? area.maxX - 300 : area.minX + 64, y: tear + 104 - (style.showsBrand ? 64 : 39), width: style.showsSong ? 236 : area.width - 128, height: 78)
        var state = (content.title + content.artist).unicodeScalars.reduce(UInt64(5381)) { $0 &* 33 &+ UInt64($1.value) }
        func next() -> CGFloat {
            state = state &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return CGFloat(1 + (state >> 40) % 3)
        }
        var x = code.minX
        while x < code.maxX {
            let bar = min(next() * 2.6, code.maxX - x)
            fill(context, CGRect(x: x, y: code.minY, width: bar, height: code.height), ink.ui())
            x += bar + next() * 2.8
        }
        brand(CGPoint(x: code.maxX, y: code.maxY + 30), ink: ink, align: .right)
        if style.showsSong { song(at: CGPoint(x: area.minX + 64, y: tear + 54), width: area.width - 128 - 280, ink: ink, size: 38) }
    }

    private func disc(_ context: CGContext, center: CGPoint, radius: CGFloat) {
        func circle(_ radius: CGFloat) -> UIBezierPath { UIBezierPath(arcCenter: center, radius: radius, startAngle: 0, endAngle: .pi * 2, clockwise: true) }
        raised(context, circle(radius), CardColor(red: 0.08, green: 0.08, blue: 0.087), blur: 36, drop: 14, shade: 0.4)
        context.setStrokeColor(UIColor(white: 1, alpha: 0.07).cgColor)
        context.setLineWidth(1.2)
        let label = radius * 0.36
        for ring in stride(from: label + 14, to: radius - 6, by: 9) { context.addPath(circle(ring).cgPath) }
        context.strokePath()
        // 两道对称的反光，看起来才像唱片而不是黑色圆片
        context.saveGState()
        circle(radius).addClip()
        let colors = [0, 0.16, 0, 0, 0.16, 0, 0].map { UIColor(white: 1, alpha: $0).cgColor } as CFArray
        if let shine = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors, locations: [0.04, 0.12, 0.2, 0.54, 0.62, 0.7, 1]) {
            CGContextDrawConicGradient(context, shine, center, 0)
        }
        context.restoreGState()
        artwork(context, CGRect(x: center.x - label, y: center.y - label, width: label * 2, height: label * 2), radius: label)
        background.ui().setFill()
        circle(radius * 0.045).fill()
    }

    // MARK: 小零件

    private func fill(_ context: CGContext, _ rect: CGRect, _ color: UIColor) {
        context.setFillColor(color.cgColor)
        context.fill(rect)
    }

    private func gradient(_ context: CGContext, _ rect: CGRect, _ colors: [UIColor], _ stops: [CGFloat]? = nil) {
        guard let value = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors.map(\.cgColor) as CFArray, locations: stops) else { return }
        context.saveGState()
        context.clip(to: rect)
        context.drawLinearGradient(value, start: CGPoint(x: 0, y: rect.minY), end: CGPoint(x: 0, y: rect.maxY), options: [.drawsAfterEndLocation])
        context.restoreGState()
    }

    private func raised(_ context: CGContext, _ path: UIBezierPath, _ color: CardColor, blur: CGFloat, drop: CGFloat, shade: CGFloat) {
        context.saveGState()
        context.setShadow(offset: CGSize(width: 0, height: drop * context.ctm.a), blur: blur * context.ctm.a, color: UIColor(white: 0, alpha: shade).cgColor)
        color.ui().setFill()
        path.fill()
        context.restoreGState()
    }

    private func artwork(_ context: CGContext, _ rect: CGRect, radius: CGFloat) {
        context.saveGState()
        UIBezierPath(roundedRect: rect, cornerRadius: radius).addClip()
        if let cover {
            let scale = max(rect.width / cover.size.width, rect.height / cover.size.height)
            let size = CGSize(width: cover.size.width * scale, height: cover.size.height * scale)
            cover.draw(in: CGRect(x: rect.midX - size.width / 2, y: rect.midY - size.height / 2, width: size.width, height: size.height))
        } else {
            gradient(context, rect, [accent.toned(0.52, 0.3...0.6).ui(), accent.toned(0.34, 0.3...0.6).ui()])
        }
        context.restoreGState()
    }

    private func song(at origin: CGPoint, width: CGFloat, ink: CardColor, size: CGFloat, align: NSTextAlignment = .left, serif: Bool? = nil) {
        line(content.title, in: CGRect(x: origin.x, y: origin.y, width: width, height: size * 1.35), font: font(size, .semibold, serif: serif), color: ink.ui(), align: align)
        line(content.artist, in: CGRect(x: origin.x, y: origin.y + size * 1.4, width: width, height: size), font: font(size * 0.74, .regular, serif: serif), color: ink.ui(0.68), align: align)
    }

    private func line(_ text: String, in rect: CGRect, font: UIFont, color: UIColor, align: NSTextAlignment) {
        let paragraph = NSMutableParagraphStyle()
        paragraph.alignment = align
        paragraph.lineBreakMode = .byTruncatingTail
        (text as NSString).draw(with: rect, options: [.usesLineFragmentOrigin, .truncatesLastVisibleLine], attributes: [.font: font, .foregroundColor: color, .paragraphStyle: paragraph], context: nil)
    }

    private func brand(_ point: CGPoint, ink: CardColor, align: NSTextAlignment) {
        guard style.showsBrand else { return }
        let x = align == .left ? point.x : align == .right ? point.x - 300 : point.x - 150
        line("NeriPlayer", in: CGRect(x: x, y: point.y - 19, width: 300, height: 40), font: font(28, .semibold, serif: false), color: ink.ui(0.6), align: align)
    }

    private func blurredCover(_ size: CGSize) -> CGImage? {
        guard let source = cover?.cgImage else { return nil }
        // 模糊以后没有细节，先缩小再模糊，又快又省内存
        let target = CGSize(width: 270, height: 270 * size.height / size.width)
        let scale = max(target.width / CGFloat(source.width), target.height / CGFloat(source.height))
        let small = CIImage(cgImage: source).transformed(by: .init(scaleX: scale, y: scale))
        let crop = CGRect(x: small.extent.midX - target.width / 2, y: small.extent.midY - target.height / 2, width: target.width, height: target.height)
        let filter = CIFilter.gaussianBlur()
        filter.inputImage = small.cropped(to: crop).clampedToExtent()
        filter.radius = Float(style.blur * 26)
        return filter.outputImage.flatMap { CIContext().createCGImage($0, from: crop) }
    }

    private func average(_ image: CGImage) -> CGFloat {
        let filter = CIFilter.areaAverage()
        let input = CIImage(cgImage: image)
        filter.inputImage = input
        filter.extent = input.extent
        var pixel = [UInt8](repeating: 0, count: 4)
        guard let output = filter.outputImage else { return 0.5 }
        CIContext().render(output, toBitmap: &pixel, rowBytes: 4, bounds: CGRect(x: 0, y: 0, width: 1, height: 1), format: .RGBA8, colorSpace: CGColorSpace(name: CGColorSpace.sRGB))
        return (CGFloat(pixel[0]) * 0.299 + CGFloat(pixel[1]) * 0.587 + CGFloat(pixel[2]) * 0.114) / 255
    }
}
