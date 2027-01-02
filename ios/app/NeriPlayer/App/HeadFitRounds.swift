import Foundation

/// 拖一次：把声音从两耳中间拖到一只耳朵旁边，再说它在哪边
nonisolated struct HeadFitRound: Equatable, Sendable {
    let number: Int
    let isOnLeft: Bool
    /// 滑块两头当作头有多大，1 是普通大小。每次都不一样，手停在老地方没有用，只能靠听
    let sizes: ClosedRange<Double>

    func size(at place: Double) -> Double { sizes.lowerBound + (sizes.upperBound - sizes.lowerBound) * min(1, max(0, place)) }
}

nonisolated enum HeadFitResult: Equatable, Sendable {
    /// 头是普通大小的几倍，直接存进设置
    case fitted(Float)
    /// 几次差得太多，说不准
    case unsteady
    /// 左边的听成右边，右边的听成左边
    case reversed
}

/// 左右各拖两次，次序打乱。听错了边的那次不算，再来一次；两次都反了，就是左右戴反了。和安卓的规矩一样
nonisolated struct HeadFitRounds: Sendable {
    static let count = 4
    private static let mostMistaken = 2
    /// 几次的标准差超过这么多，平均下来也没有意义
    private static let unsteady = 0.3

    private let sides = [true, true, false, false].shuffled()
    private var heard: [Double] = []
    private var mistaken = 0
    private(set) var now: HeadFitRound?
    private(set) var result: HeadFitResult?

    init() { now = next() }

    private func next() -> HeadFitRound? {
        guard heard.count < sides.count else { return nil }
        return HeadFitRound(number: heard.count + 1, isOnLeft: sides[heard.count], sizes: .random(in: 0...0.25) ... .random(in: 1.5...1.9))
    }

    /// 拖到 `place` 时觉得正好，并且听着在左边或者右边
    mutating func answer(at place: Double, isLeft: Bool) {
        guard let round = now else { return }
        if isLeft == round.isOnLeft { heard.append(round.size(at: place)) } else { mistaken += 1 }
        now = mistaken < Self.mostMistaken ? next() : nil
        if now == nil { result = mistaken < Self.mostMistaken ? Self.fitted(heard) : .reversed }
    }

    /// 各次的平均，再按稳不稳往普通大小收：人和人的头差不出多少，几次差得越多，越可能只是没听准
    static func fitted(_ heard: [Double]) -> HeadFitResult {
        let mean = heard.reduce(0, +) / Double(heard.count)
        let spread = heard.reduce(0) { $0 + ($1 - mean) * ($1 - mean) } / Double(heard.count - 1)
        guard spread.squareRoot() <= unsteady else { return .unsteady }
        let range = SpatialTaste.heads, apart = Double(range.upperBound - 1), likely = apart * apart
        let head = 1 + likely / (likely + spread / Double(heard.count)) * (mean - 1)
        return .fitted(Float((min(1 + apart, max(1 - apart, head)) * 100).rounded() / 100))
    }
}
