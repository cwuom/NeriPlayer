// 把 iPhone Duo 三种状态的截图合成一张图，给 README 用
// swift duo-picture.swift 合上.png 展开.png 半折.png 输出.png 合上的说明 展开的说明 半折的说明
import AppKit
import CoreImage

let arguments = CommandLine.arguments
guard arguments.count == 8 else { fatalError("需要 3 张截图、输出路径和 3 段说明") }

func load(_ path: String) -> CGImage {
    guard let source = CGImageSourceCreateWithURL(URL(filePath: path) as CFURL, nil), let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { fatalError(path) }
    return image
}

let closed = load(arguments[1]), open = load(arguments[2]), standing = load(arguments[3])
let size = CGSize(width: 2760, height: 1050)
let space = CGColorSpace(name: CGColorSpace.sRGB)!
let canvas = CGContext(data: nil, width: Int(size.width), height: Int(size.height), bitsPerComponent: 8, bytesPerRow: 0, space: space, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
canvas.interpolationQuality = .high

/// 一块屏幕：细金属边、黑边和圆角。原点在左下
func panel(_ image: CGImage, width: CGFloat, corner: CGFloat) -> CGImage {
    let height = (width * CGFloat(image.height) / CGFloat(image.width)).rounded(), rim: CGFloat = 5, edge: CGFloat = 18
    let whole = CGRect(x: 0, y: 0, width: width + edge * 2, height: height + edge * 2)
    let context = CGContext(data: nil, width: Int(whole.width), height: Int(whole.height), bitsPerComponent: 8, bytesPerRow: 0, space: space, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    context.interpolationQuality = .high
    func shape(_ inset: CGFloat) -> CGPath { CGPath(roundedRect: whole.insetBy(dx: inset, dy: inset), cornerWidth: corner - inset, cornerHeight: corner - inset, transform: nil) }
    for (inset, color) in [(0, CGColor(srgbRed: 0.55, green: 0.55, blue: 0.59, alpha: 1)), (rim, CGColor(srgbRed: 0.03, green: 0.03, blue: 0.04, alpha: 1))] {
        context.addPath(shape(inset))
        context.setFillColor(color)
        context.fillPath()
    }
    context.addPath(shape(edge))
    context.clip()
    context.draw(image, in: CGRect(x: edge, y: edge, width: width, height: height))
    return context.makeImage()!
}

func shadowed(_ body: () -> Void) {
    canvas.saveGState()
    canvas.setShadow(offset: CGSize(width: 0, height: -16), blur: 46, color: CGColor(gray: 0, alpha: 0.32))
    body()
    canvas.restoreGState()
}

/// 把矩形图片贴到一个四边形里
func tilt(_ image: CGImage, topLeft: CGPoint, topRight: CGPoint, bottomRight: CGPoint, bottomLeft: CGPoint) {
    let filter = CIFilter(name: "CIPerspectiveTransform")!
    filter.setValue(CIImage(cgImage: image), forKey: kCIInputImageKey)
    for (key, point) in [("inputTopLeft", topLeft), ("inputTopRight", topRight), ("inputBottomRight", bottomRight), ("inputBottomLeft", bottomLeft)] {
        filter.setValue(CIVector(cgPoint: point), forKey: key)
    }
    let output = filter.outputImage!
    canvas.draw(CIContext().createCGImage(output, from: output.extent, format: .RGBA8, colorSpace: space)!, in: output.extent)
}

func caption(_ text: String, center: CGFloat) {
    let label = NSAttributedString(string: text, attributes: [.font: NSFont.systemFont(ofSize: 40, weight: .medium), .foregroundColor: NSColor(srgbRed: 0.52, green: 0.52, blue: 0.56, alpha: 1)])
    let line = CTLineCreateWithAttributedString(label), width = CTLineGetTypographicBounds(line, nil, nil, nil)
    canvas.textPosition = CGPoint(x: center - width / 2, y: 40)
    CTLineDraw(line, canvas)
}

let floor: CGFloat = 150

// 合上：外屏
let outer = panel(closed, width: 548, corner: 74)
shadowed { canvas.draw(outer, in: CGRect(x: 60, y: floor, width: CGFloat(outer.width), height: CGFloat(outer.height))) }
caption(arguments[5], center: 60 + CGFloat(outer.width) / 2)

// 展开：内屏，折痕是一条很淡的竖线
let inner = panel(open, width: 1134, corner: 64), innerX: CGFloat = 715
shadowed { canvas.draw(inner, in: CGRect(x: innerX, y: floor, width: CGFloat(inner.width), height: CGFloat(inner.height))) }
let crease = CGGradient(colorsSpace: space, colors: [CGColor(gray: 0, alpha: 0), CGColor(gray: 0, alpha: 0.07), CGColor(gray: 1, alpha: 0.05), CGColor(gray: 0, alpha: 0)] as CFArray, locations: [0, 0.45, 0.6, 1])!
let middle = innerX + CGFloat(inner.width) / 2
canvas.saveGState()
canvas.clip(to: CGRect(x: middle - 22, y: floor + 18, width: 44, height: CGFloat(inner.height) - 36))
canvas.drawLinearGradient(crease, start: CGPoint(x: middle - 22, y: 0), end: CGPoint(x: middle + 22, y: 0), options: [])
canvas.restoreGState()
caption(arguments[6], center: middle)

// 半折立在桌上：上半屏立着，下半屏平放，朝自己这边越来越宽
let whole = panel(standing, width: 1100, corner: 74), half = whole.height / 2
let upper = whole.cropping(to: CGRect(x: 0, y: 0, width: whole.width, height: half))!
let lower = whole.cropping(to: CGRect(x: 0, y: half, width: whole.width, height: whole.height - half))!
let center: CGFloat = 2330, hinge = floor + 368
shadowed {
    tilt(lower, topLeft: CGPoint(x: center - 312, y: hinge), topRight: CGPoint(x: center + 312, y: hinge), bottomRight: CGPoint(x: center + 376, y: floor), bottomLeft: CGPoint(x: center - 376, y: floor))
}
tilt(upper, topLeft: CGPoint(x: center - 298, y: hinge + 430), topRight: CGPoint(x: center + 298, y: hinge + 430), bottomRight: CGPoint(x: center + 312, y: hinge - 1), bottomLeft: CGPoint(x: center - 312, y: hinge - 1))
// 平放的那一半稍暗一点，看得出两半不在一个面上
let shade = CGMutablePath()
shade.addLines(between: [CGPoint(x: center - 312, y: hinge), CGPoint(x: center + 312, y: hinge), CGPoint(x: center + 330, y: hinge - 90), CGPoint(x: center - 330, y: hinge - 90)])
canvas.saveGState()
canvas.addPath(shade)
canvas.clip()
canvas.drawLinearGradient(CGGradient(colorsSpace: space, colors: [CGColor(gray: 0, alpha: 0.22), CGColor(gray: 0, alpha: 0)] as CFArray, locations: [0, 1])!, start: CGPoint(x: 0, y: hinge), end: CGPoint(x: 0, y: hinge - 90), options: [])
canvas.restoreGState()
caption(arguments[7], center: center)

let destination = CGImageDestinationCreateWithURL(URL(filePath: arguments[4]) as CFURL, "public.png" as CFString, 1, nil)!
CGImageDestinationAddImage(destination, canvas.makeImage()!, nil)
CGImageDestinationFinalize(destination)
