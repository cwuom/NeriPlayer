import Foundation
@testable import NeriPlayer
import Testing

/// 摆位图上的位置和设置之间怎么换算
struct PlacementStageTests {
    /// 手指按在现在画着的地方
    private func finger(on part: StagePart, _ taste: SpatialTaste) -> StageSpot {
        let spot = part.spot(in: taste), turned = spot.angle * .pi / 180, far = part.distance(at: spot.level)
        return part.spot(x: sin(turned) * far, y: -cos(turned) * far)
    }

    private func put(_ part: StagePart, _ angle: Float, _ level: Float) -> SpatialTaste {
        var taste = SpatialTaste()
        part.put(part.settled(StageSpot(angle: angle, level: level)), in: &taste)
        return taste
    }

    private func isSame(_ a: SpatialTaste, _ b: SpatialTaste) -> Bool {
        let values: (SpatialTaste) -> [Float] = { [$0.voice, $0.bass, $0.drums, $0.others, $0.drumsBehind, $0.behind, $0.centre, $0.open, $0.low, $0.high, $0.tone, $0.balance, $0.room, $0.head] }
        return a.way == b.way && a.calibrates == b.calibrates && zip(values(a), values(b)).allSatisfy { abs($0 - $1) < 1e-4 }
    }

    @Test func pickingASoundUpWithoutMovingItChangesNothing() {
        for taste in [SpatialTaste(), SpatialTaste(voice: 2, drums: 4, bass: -3, others: -6, behind: 1.5, drumsBehind: 0.5), SpatialTaste(behind: 0, drumsBehind: 1)] {
            for part in StagePart.allCases {
                var after = taste
                part.put(part.settled(finger(on: part, taste)), in: &after)
                #expect(isSame(after, taste), "\(part) \(taste)")
            }
        }
    }

    @Test func closerIsLouderAndOnlyAsFarAsTheSlidersGo() {
        #expect(StagePart.voice.spot(x: 0, y: 0).level == 6 && StagePart.voice.spot(x: 0, y: -2).level == -6)
        #expect(StagePart.voice.spot(x: 0.5, y: -0.5).angle == 0, "人声一直在正中")
        #expect(StagePart.bass.spot(x: 0, y: 0.9).level == 6, "拖到身后就是最近")
        #expect(StagePart.allCases.allSatisfy { $0.distance(at: 6) < $0.distance(at: 0) && $0.distance(at: -6) <= 1 })
    }

    @Test func turningMovesBetweenTheFrontAndBehind() {
        #expect(isSame(put(.drums, 110, 0.3), SpatialTaste(drumsBehind: 1)))
        #expect(isSame(put(.drums, 33, -0.4), SpatialTaste()))
        #expect(isSame(put(.others, 78, 0), SpatialTaste()))
        #expect(isSame(put(.others, 30, 1.4), SpatialTaste(others: 1.5, behind: 0)))
        #expect(isSame(put(.others, 110, 0), SpatialTaste(behind: 2)))
        #expect(StagePart.drums.spot(x: 0, y: -0.7).angle == 30 && StagePart.drums.spot(x: 0, y: 0.7).angle == 110)
    }

    @Test func whereASoundIsCanBeTold() {
        #expect(StagePart.voice.side(of: StageSpot(angle: 0, level: 0)) == nil)
        #expect([30, 75, 110].map { StagePart.others.side(of: StageSpot(angle: $0, level: 0)) } == [.front, .sides, .behind])
    }
}
