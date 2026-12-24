import Foundation
import NeriCore

/// 情绪的起势：同一种情绪在进度条、统计和标签里是同一种轮廓，数值和安卓相同
nonisolated struct SwellShape: Equatable, Sendable {
    /// 从起到顶占整段的比例，越小越突然
    var rise: Double
    /// 顶部有多饱满，越大越像高原，越小越像山尖
    var crest: Double
    var height: Double
    /// 播放到这里时起伏的幅度，和一个周期里起伏几次
    var ripple: Double
    var cycles: Double

    /// 激昂：陡起，顶部饱满
    static let surge = SwellShape(rise: 0.22, crest: 2.4, height: 1, ripple: 0.17, cycles: 2)
    /// 明亮：匀称饱满
    static let bloom = SwellShape(rise: 0.42, crest: 1.7, height: 0.9, ripple: 0.13, cycles: 2)
    /// 舒缓：低而宽，慢慢呼吸
    static let drift = SwellShape(rise: 0.5, crest: 1.2, height: 0.7, ripple: 0.10, cycles: 1)
    /// 低回：先涌起，再长长地退下去
    static let ebb = SwellShape(rise: 0.28, crest: 1, height: 0.84, ripple: 0.09, cycles: 1)

    func lift(at position: Double, peak: Double? = nil) -> Double {
        guard position > 0, position < 1 else { return 0 }
        let peak = peak ?? rise
        let slope = position < peak ? position / peak : (1 - position) / (1 - peak)
        return (1 - pow(1 - smooth(slope), crest)) * height
    }
}

nonisolated func smooth(_ value: Double) -> Double {
    let part = min(1, max(0, value))
    return part * part * (3 - 2 * part)
}

extension Mood {
    nonisolated var swell: SwellShape {
        switch self {
        case .energetic, .euphoric, .passionate, .confident, .tense: .surge
        case .calm, .relaxed, .healing, .dreamy: .drift
        case .sad, .lonely, .heartbroken, .melancholy, .longing: .ebb
        case .happy, .sweet, .romantic: .bloom
        }
    }
}

/// 进度条上的全部高潮，位置都是 0 到 1 的比例：主高潮隆得最高，其余的矮一些、淡一些
nonisolated struct ChorusSwell: Equatable, Sendable {
    struct Mark: Equatable, Sendable {
        var start: Double
        var end: Double
        var peak: Double
        var prominence = 1.0
        var span: Double { end - start }

        func contains(_ fraction: Double) -> Bool { fraction >= start && fraction <= end }

        /// 播放位置离这一处有多近：里面是 1，外面在肩宽以内淡到 0
        func presence(at progress: Double, shoulder: Double) -> Double {
            let distance = max(start - progress, progress - end, 0)
            return shoulder <= 0 ? (distance == 0 ? 1 : 0) : 1 - smooth(distance / shoulder)
        }

        fileprivate func trimmed(_ from: Double, _ to: Double) -> Mark? {
            if from == start, to == end { return self }
            guard to - from >= ChorusSwell.minSpan else { return nil }
            let inset = (to - from) * ChorusSwell.peakInset
            return Mark(start: from, end: to, peak: min(to - inset, max(from + inset, peak)), prominence: prominence)
        }
    }

    var main: Mark
    var others: [Mark]
    var shape: SwellShape
    /// 占比高的在前，最多三种
    var moods: [Mood]
    var marks: [Mark] { others + [main] }

    private static let minSpan = 0.01, maxSpan = 0.6, minor = 0.5, peakInset = 0.15

    init?(_ insight: SongInsight?, durationMs: Int64) {
        guard let insight, durationMs > 0, let first = insight.chorus.first else { return nil }
        let moods = insight.moods.prefix(3).compactMap { Mood(rawValue: $0.mood) }, shape = moods.first?.swell ?? .bloom
        func mark(_ span: ChorusMark, _ prominence: Double) -> Mark? {
            let duration = Double(durationMs)
            let start = min(1, max(0, Double(span.startMs) / duration)), end = min(1, max(0, Double(span.endMs) / duration)), width = end - start
            // 颠倒的、超出歌长的、占了大半首歌的都没有指示意义
            guard width >= Self.minSpan, width <= Self.maxSpan else { return nil }
            let peak = span.peakMs >= 0 ? Double(span.peakMs) / duration : start + width * shape.rise
            return Mark(start: start, end: end, peak: min(end - width * Self.peakInset, max(start + width * Self.peakInset, peak)), prominence: prominence)
        }
        // 只是粗略估计的主高潮不突出
        guard let main = mark(first, insight.isChorusTentative ? Self.minor : 1) else { return nil }
        let rest = insight.chorus.dropFirst().compactMap { span -> Mark? in
            guard let found = mark(span, Self.minor) else { return nil }
            return found.start < main.start ? found.trimmed(found.start, min(found.end, main.start)) : found.trimmed(max(found.start, main.end), found.end)
        }
        // 首尾有重叠的各占一段，点的时候才分得清是哪一处
        var placed: [Mark] = []
        for found in rest.sorted(by: { $0.start < $1.start }) {
            if let next = found.trimmed(max(found.start, placed.last?.end ?? 0), found.end) { placed.append(next) }
        }
        (self.main, others, self.shape, self.moods) = (main, placed, shape, moods)
    }

    /// 点在哪一处隆起上，就从那一处的开头放；已经在里面时是想微调，不吸附
    func target(of fraction: Double, playing progress: Double) -> Double {
        guard let mark = marks.last(where: { $0.contains(fraction) }), !mark.contains(progress) else { return fraction }
        return mark.start
    }

    /// 轨道在这里隆起多少。播放头所在的那一处带着起伏
    func lift(at fraction: Double, progress: Double, phase: Double, shoulder: Double) -> Double {
        var lift = 0.0
        for mark in marks {
            let left = mark.start - shoulder, width = mark.end + shoulder - left
            guard fraction > left, fraction < left + width else { continue }
            let still = shape.lift(at: (fraction - left) / width, peak: (mark.peak - left) / width) * mark.prominence
                * (shoulder > 0 ? smooth(min(fraction, 1 - fraction) / shoulder) : 1)
            guard still > lift else { continue }
            let presence = mark.presence(at: progress, shoulder: shoulder)
            let wave = presence > 0 ? shape.ripple * sin(phase * shape.cycles - (fraction - mark.start) / mark.span * 1.2 * 2 * .pi) : 0
            lift = max(lift, still * (1 + wave * presence))
        }
        return lift
    }

    func isStill(at progress: Double, shoulder: Double) -> Bool { marks.allSatisfy { $0.presence(at: progress, shoulder: shoulder) == 0 } }

    /// 主情绪落在最高点，另外两种在两侧晕开；出了这一段回到轨道本色，看不到边界。
    /// 返回位置和颜色：颜色用第几种情绪、上多少色表示，本色是 nil
    func stops(shoulder: Double) -> [(at: Double, mood: Int?, amount: Double)] {
        let echo = 0.55, inset = main.span * 0.14, strength = main.prominence < 1 ? echo : 1
        // 顶点可能紧挨着开头，颜色仍在中段过渡，不然另外两种会挤成一条窄边
        let heart = min(main.end - main.span * 0.42, max(main.start + main.span * 0.42, main.peak))
        var sections = others.map { mark -> [(Double, Int?, Double)] in
            let soft = min(shoulder, mark.span / 2)
            return [(mark.start + soft, 0, echo), (mark.end - soft, 0, echo)]
        }
        sections.append([(main.start + inset, 1, strength), (heart, 0, strength), (main.end - inset, 2, strength)])
        sections.sort { $0[0].0 < $1[0].0 }
        let fade = shoulder + inset
        var stops: [(Double, Int?, Double)] = [(0, nil, 0), (sections[0][0].0 - fade, nil, 0)]
        for (index, section) in sections.enumerated() {
            stops += section
            let end = section[section.count - 1]
            guard index + 1 < sections.count else { stops.append((end.0 + fade, nil, 0)); break }
            let next = sections[index + 1][0], gap = next.0 - end.0
            if gap >= fade * 2 {
                stops += [(end.0 + fade, nil, 0), (next.0 - fade, nil, 0)]
            } else {
                // 靠得太近来不及褪尽，中间淡下去一些，不留硬边
                stops.append((end.0 + gap / 2, 0, (end.2 + next.2) / 2 * (1 - min(1, max(0, gap / (fade * 2))))))
            }
        }
        stops.append((1, nil, 0))
        var last = 0.0
        return stops.map { stop in
            last = min(1, max(last, stop.0))
            return (last, stop.1, stop.2)
        }
    }
}
