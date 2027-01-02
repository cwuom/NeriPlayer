import CoreGraphics
import Foundation

/// 拖长音的词：唱的时候逐字放大、发光。规则和安卓端一致，同一句歌词在两边的效果相同
nonisolated struct HeldWord: Hashable, Sendable {
    /// 在这一行里的第几个。一个词可能由几个音节组成
    let id: Int
    let start: Double
    let end: Double
    /// 整个词有几个字，这个音节从第几个字开始
    let length: Int
    let offset: Int

    /// 每个字比一般的词多拖了多久，拖得越久动得越明显
    private var intensity: Double { min(1, max(0, (end - start - Self.minimumPerCharacter * Double(length)) / 1_000)) }

    /// 放到最大时放大多少
    var swellPeak: Double { 0.1 * intensity }

    struct Motion: Equatable {
        /// 放大了多少，0 是原来的大小
        var swell: Double
        /// 还差多少没抬到位，1 是还没动，0 是到位，负的是抬过了头
        var drop: Double
        /// 发光有多强，最强时略大于 1
        var glow: Double
    }

    /// 词里第 `index` 个字现在的样子。前面的字先动，每个字用掉整个词八成的时间
    func motion(of index: Double, at time: Double) -> Motion {
        let each = (end - start) * 0.8
        let ratio = length > 1 ? index / Double(length - 1) : 0.5
        let progress = min(1, max(0, (time - start - (end - start - each) * ratio) / max(1, each)))
        let left = 1 - progress, dip = 0.5 * intensity
        return Motion(
            swell: 4 * swellPeak * progress * left,
            drop: left * ((2 + 4 * dip) * left - 1 - 4 * dip),
            glow: progress * left / 0.21
        )
    }

    /// 放大时两头最多往外伸出这么多，太宽的词就少放大一些，不然头尾会被推出屏幕边
    static func swellFactor(width: CGFloat, peak: Double, maximum: CGFloat) -> Double {
        let overhang = width / 2 * peak
        return overhang > maximum ? maximum / overhang : 1
    }

    // MARK: 哪些词算

    private static let minimumDuration = 1_000.0
    private static let minimumPerCharacter = 200.0

    /// 和 `words` 一一对应，不算的是空的
    static func find(in words: [LyricRow.Word]) -> [HeldWord?] {
        var result: [HeldWord?] = []
        for word in split(words, after: { $0.text.last?.isWhitespace == true }) {
            let text = word.map(\.text).joined()
            for part in parts(of: word) {
                let length = part.reduce(0) { $0 + $1.text.count }
                guard let first = part.first, let last = part.last, length > 0, !staysCalm(text) else {
                    result += part.map { _ in nil }
                    continue
                }
                let duration = last.end - first.start
                let isHeld = duration >= minimumDuration && duration / Double(length) > minimumPerCharacter
                var offset = 0
                let id = result.count
                for syllable in part {
                    result.append(isHeld ? HeldWord(id: id, start: first.start, end: last.end, length: length, offset: offset) : nil)
                    offset += syllable.text.count
                }
            }
        }
        return result
    }

    private static func split(_ words: [LyricRow.Word], after ends: (LyricRow.Word) -> Bool) -> [[LyricRow.Word]] {
        var groups: [[LyricRow.Word]] = [], startsNew = true
        for word in words {
            if startsNew { groups.append([word]) } else { groups[groups.count - 1].append(word) }
            startsNew = ends(word)
        }
        return groups
    }

    /// 没有空格的中文、日文会和前面的英文连成一个“词”，一直到句尾。整句一起放大会把头尾推出去，
    /// 所以那些字各算各的；标点跟着前面的字
    private static func parts(of word: [LyricRow.Word]) -> [[LyricRow.Word]] {
        var parts: [[LyricRow.Word]] = [], isAfterCjk = false
        for syllable in word {
            let isMark = syllable.text.allSatisfy { $0.isPunctuation || $0.isSymbol || $0.isWhitespace }
            let isCjk = !isMark && syllable.text.unicodeScalars.contains(where: \.isCjk)
            if parts.isEmpty || (!isMark && (isCjk || isAfterCjk)) { parts.append([syllable]) } else { parts[parts.count - 1].append(syllable) }
            if !isMark { isAfterCjk = isCjk }
        }
        return parts
    }

    /// 全是中文、日文、韩文的，以及字母连写的阿拉伯文、天城文，只点亮，不逐字放大
    private static func staysCalm(_ text: String) -> Bool {
        let scalars = text.filter { !($0.isPunctuation || $0.isSymbol || $0.isWhitespace) }.unicodeScalars
        return scalars.isEmpty || scalars.allSatisfy(\.isCjk) || scalars.contains(where: \.joinsItsLetters)
    }
}

private extension Unicode.Scalar {
    nonisolated var isCjk: Bool {
        switch value {
        case 0x1100...0x11FF, 0x3000...0x30FF, 0x3130...0x318F, 0x3400...0x4DBF, 0x4E00...0x9FFF, 0xAC00...0xD7AF, 0xF900...0xFAFF, 0x20000...0x323AF: true
        default: false
        }
    }

    nonisolated var joinsItsLetters: Bool {
        switch value {
        case 0x0600...0x06FF, 0x0750...0x077F, 0x0870...0x08FF, 0xFB50...0xFDFF, 0xFE70...0xFEFF, 0x0900...0x097F, 0xA8E0...0xA8FF: true
        default: false
        }
    }
}
