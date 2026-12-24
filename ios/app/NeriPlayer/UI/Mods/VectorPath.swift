import SwiftUI

/// 把 SVG 的路径文字变成能画的路径，写错的返回 nil。模组的图标都用它
nonisolated struct VectorPath {
    private var path = Path()
    private var point = CGPoint.zero
    private var start = CGPoint.zero
    /// 上一段曲线的控制点，S 和 T 要接着它往前走
    private var control: CGPoint?
    private var isCubic = false

    static func parse(_ text: String) -> Path? {
        var reader = Reader(text)
        var drawing = VectorPath()
        guard let first = reader.command(), first.uppercased() == "M" else { return nil }
        var command = first
        while true {
            guard drawing.apply(command, &reader) else { return nil }
            if let next = reader.command() {
                command = next
            } else if reader.isAtEnd {
                return drawing.path
            } else if command == "M" {
                command = "L"
            } else if command == "m" {
                command = "l"
            } else if command.uppercased() == "Z" {
                return nil
            }
        }
    }

    private mutating func apply(_ command: Character, _ reader: inout Reader) -> Bool {
        let origin = command.isLowercase ? point : .zero
        switch command.uppercased() {
        case "M":
            guard let end = reader.point(from: origin) else { return false }
            path.move(to: end)
            start = end
            move(to: end)
        case "L":
            guard let end = reader.point(from: origin) else { return false }
            line(to: end)
        case "H":
            guard let x = reader.number() else { return false }
            line(to: CGPoint(x: origin.x + x, y: point.y))
        case "V":
            guard let y = reader.number() else { return false }
            line(to: CGPoint(x: point.x, y: origin.y + y))
        case "C":
            guard let first = reader.point(from: origin), let second = reader.point(from: origin), let end = reader.point(from: origin) else { return false }
            curve(first, second, end)
        case "S":
            guard let second = reader.point(from: origin), let end = reader.point(from: origin) else { return false }
            curve(mirrored(isCubic), second, end)
        case "Q":
            guard let middle = reader.point(from: origin), let end = reader.point(from: origin) else { return false }
            bend(middle, end)
        case "T":
            guard let end = reader.point(from: origin) else { return false }
            bend(mirrored(!isCubic), end)
        case "A":
            guard let rx = reader.number(), let ry = reader.number(), let turn = reader.number(), let large = reader.flag(), let sweep = reader.flag(),
                  let end = reader.point(from: origin) else { return false }
            arc(rx: abs(rx), ry: abs(ry), turn: turn * .pi / 180, large: large, sweep: sweep, to: end)
        case "Z":
            path.closeSubpath()
            move(to: start)
        default: return false
        }
        return true
    }

    private mutating func move(to end: CGPoint, control: CGPoint? = nil, isCubic: Bool = false) {
        point = end
        self.control = control
        self.isCubic = isCubic
    }

    private mutating func line(to end: CGPoint) {
        path.addLine(to: end)
        move(to: end)
    }

    private mutating func curve(_ first: CGPoint, _ second: CGPoint, _ end: CGPoint) {
        path.addCurve(to: end, control1: first, control2: second)
        move(to: end, control: second, isCubic: true)
    }

    private mutating func bend(_ middle: CGPoint, _ end: CGPoint) {
        path.addQuadCurve(to: end, control: middle)
        move(to: end, control: middle)
    }

    /// 前一段不是同一种曲线时，控制点就是当前位置
    private func mirrored(_ continues: Bool) -> CGPoint {
        guard continues, let control else { return point }
        return CGPoint(x: 2 * point.x - control.x, y: 2 * point.y - control.y)
    }

    /// SVG 给的是两端和半径，先换算出圆心，再每四分之一圈用一段三次曲线
    private mutating func arc(rx: CGFloat, ry: CGFloat, turn: CGFloat, large: Bool, sweep: Bool, to end: CGPoint) {
        guard rx > 0, ry > 0, end != point else { return line(to: end) }
        let (cosine, sine) = (cos(turn), sin(turn))
        let half = CGPoint(x: (point.x - end.x) / 2, y: (point.y - end.y) / 2)
        let local = CGPoint(x: cosine * half.x + sine * half.y, y: cosine * half.y - sine * half.x)
        let reach = local.x * local.x / (rx * rx) + local.y * local.y / (ry * ry)
        // 半径不够长时按比例放大到刚好够
        let grow = max(1, reach.squareRoot())
        let (a, b) = (rx * grow, ry * grow)
        let rest = max(0, 1 / max(reach, 1e-12) * grow * grow - 1).squareRoot() * (large == sweep ? -1 : 1)
        let middle = CGPoint(x: rest * a * local.y / b, y: -rest * b * local.x / a)
        let center = CGPoint(x: cosine * middle.x - sine * middle.y + (point.x + end.x) / 2, y: sine * middle.x + cosine * middle.y + (point.y + end.y) / 2)
        let from = atan2((local.y - middle.y) / b, (local.x - middle.x) / a)
        var span = atan2((-local.y - middle.y) / b, (-local.x - middle.x) / a) - from
        if sweep, span < 0 { span += 2 * .pi }
        if !sweep, span > 0 { span -= 2 * .pi }
        let pieces = max(1, Int((abs(span) / (.pi / 2)).rounded(.up)))
        let step = span / CGFloat(pieces)
        let handle = 4 / 3 * tan(step / 4)
        let place = CGAffineTransform(a: cosine * a, b: sine * a, c: -sine * b, d: cosine * b, tx: center.x, ty: center.y)
        for piece in 0..<pieces {
            let first = from + step * CGFloat(piece)
            let last = first + step
            curve(
                CGPoint(x: cos(first) - handle * sin(first), y: sin(first) + handle * cos(first)).applying(place),
                CGPoint(x: cos(last) + handle * sin(last), y: sin(last) - handle * cos(last)).applying(place),
                piece == pieces - 1 ? end : CGPoint(x: cos(last), y: sin(last)).applying(place)
            )
        }
        move(to: end)
    }

    private struct Reader {
        private let text: [UInt8]
        private var index = 0

        init(_ text: String) { self.text = Array(text.utf8) }

        private mutating func skipSeparators() {
            while index < text.count, text[index] <= 32 || text[index] == UInt8(ascii: ",") { index += 1 }
        }

        var isAtEnd: Bool { text[index...].allSatisfy { $0 <= 32 || $0 == UInt8(ascii: ",") } }

        mutating func command() -> Character? {
            skipSeparators()
            guard index < text.count, Character(UnicodeScalar(text[index])).isLetter else { return nil }
            defer { index += 1 }
            return Character(UnicodeScalar(text[index]))
        }

        /// 数字之间可以不留空，例如 `1.5.5-2`
        mutating func number() -> CGFloat? {
            skipSeparators()
            let begin = index
            if index < text.count, text[index] == UInt8(ascii: "-") || text[index] == UInt8(ascii: "+") { index += 1 }
            digits()
            if index < text.count, text[index] == UInt8(ascii: ".") {
                index += 1
                digits()
            }
            if index + 1 < text.count, text[index] == UInt8(ascii: "e") || text[index] == UInt8(ascii: "E") {
                let mark = index
                index += 1
                if text[index] == UInt8(ascii: "-") || text[index] == UInt8(ascii: "+") { index += 1 }
                let before = index
                digits()
                if index == before { index = mark }
            }
            guard let value = Double(String(decoding: text[begin..<index], as: UTF8.self)), value.isFinite else { return nil }
            return value
        }

        private mutating func digits() { while index < text.count, (48...57).contains(text[index]) { index += 1 } }

        /// 圆弧的两个开关可以和后面的数字连着写
        mutating func flag() -> Bool? {
            skipSeparators()
            guard index < text.count, text[index] == 48 || text[index] == 49 else { return nil }
            defer { index += 1 }
            return text[index] == 49
        }

        mutating func point(from origin: CGPoint) -> CGPoint? {
            guard let x = number(), let y = number() else { return nil }
            return CGPoint(x: origin.x + x, y: origin.y + y)
        }
    }
}
