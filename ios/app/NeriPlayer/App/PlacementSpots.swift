import Foundation

/// 摆位图上能拖的声音
nonisolated enum StagePart: CaseIterable, Identifiable, Sendable {
    case bass, others, drums, voice

    /// 前方和环绕的音箱离正前方多少度，和核心用的角度一致
    private static let front: Float = 30, around: Float = 110
    /// 按歌算的包围感画在这里
    private static let usual: Float = 75
    /// 离标准位置不到这么多就吸过去
    private static let snap = StageSpot(angle: 5, level: 0.6)

    var id: Self { self }

    /// 能不能换方向。人声一直在正中，贝斯听不出方向
    var turns: Bool { self == .drums || self == .others }

    /// 平常离人多远，1 是最外面那一圈
    var home: Float {
        switch self {
        case .bass: 0.38
        case .voice: 0.79
        case .drums, .others: 0.74
        }
    }

    /// 每响一分贝往人那边靠多少，贝斯离得近，挪得少一些
    private var perDecibel: Float { self == .bass ? 0.016 : 0.034 }

    func distance(at level: Float) -> Float { home - level * perDecibel }

    func spot(in taste: SpatialTaste) -> StageSpot {
        switch self {
        case .voice: StageSpot(angle: 0, level: taste.voice)
        case .bass: StageSpot(angle: 0, level: taste.bass)
        case .drums: StageSpot(angle: Self.front + taste.drumsBehind * (Self.around - Self.front), level: taste.drums)
        case .others: StageSpot(angle: Self.angle(behind: taste.behind), level: taste.others)
        }
    }

    func put(_ spot: StageSpot, in taste: inout SpatialTaste) {
        switch self {
        case .voice: taste.voice = spot.level
        case .bass: taste.bass = spot.level
        case .drums: (taste.drumsBehind, taste.drums) = (((spot.angle - Self.front) / (Self.around - Self.front)).stepped(0.05), spot.level)
        case .others: (taste.behind, taste.others) = (Self.behind(at: spot.angle).stepped(0.05), spot.level)
        }
    }

    private static func angle(behind: Float) -> Float {
        behind <= 1 ? front + behind * (usual - front) : usual + (behind - 1) * (around - usual)
    }

    private static func behind(at angle: Float) -> Float {
        angle <= usual ? (angle - front) / (usual - front) : min(SpatialTaste.depths.upperBound, 1 + (angle - usual) / (around - usual))
    }

    /// 手指在 (`x`, `y`)：人在原点，往下是身后，1 是最外面那一圈
    func spot(x: Float, y: Float) -> StageSpot {
        let distance = turns ? hypot(x, y) : max(0, -y), range = SpatialTaste.strengths
        let level = min(range.upperBound, max(range.lowerBound, (home - distance) / perDecibel))
        let angle = turns ? min(Self.around, max(Self.front, atan2(abs(x), -y) * 180 / .pi)) : 0
        return StageSpot(angle: angle, level: level)
    }

    /// 松手以后停在哪里：响度只停在半分贝上，靠近平常的位置就吸过去
    func settled(_ spot: StageSpot) -> StageSpot {
        let usual = self.spot(in: SpatialTaste())
        return StageSpot(
            angle: abs(spot.angle - usual.angle) < Self.snap.angle ? usual.angle : spot.angle,
            level: abs(spot.level) < Self.snap.level ? 0 : spot.level.stepped(0.5)
        )
    }

    enum Side { case front, sides, behind }

    /// 在人的哪一边；不换方向的没有
    func side(of spot: StageSpot) -> Side? {
        guard turns else { return nil }
        return spot.angle < 52 ? .front : spot.angle <= 93 ? .sides : .behind
    }
}

/// 一种声音在哪里：离正前方多少度，比平常响多少分贝
nonisolated struct StageSpot: Equatable, Sendable {
    var angle: Float
    var level: Float
}

private nonisolated extension Float {
    func stepped(_ step: Float) -> Float { (self / step).rounded() * step }
}
