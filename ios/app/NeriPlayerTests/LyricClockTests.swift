import Testing
@testable import NeriPlayer

/// 逐字点亮什么时候画、什么时候歇
struct LyricClockTests {
    private static let frame = 1.0 / 60

    private func run(_ moments: [(at: Double, now: Double)]) -> [Bool] {
        var pace = LyricPace()
        return moments.map { pace.takes(at: $0.at, until: $0.at + Self.frame, now: $0.now) }
    }

    @Test func drawsEveryFrameWhileKeepingUp() {
        let drawn = run((0..<120).map { (Double($0) * Self.frame, Double($0) * Self.frame + 0.001) })
        #expect(drawn.allSatisfy { $0 })
    }

    @Test func restsTwoFramesAfterMissingOne() {
        // 第 5 帧没赶上
        let frames = [0, 1, 2, 3, 4, 6, 7, 8, 9, 10].map { Double($0) * Self.frame }
        #expect(run(frames.map { ($0, $0 + 0.001) }) == [true, true, true, true, true, false, false, true, true, true])
    }

    @Test func restsWhenCalledLate() {
        let frames = (0..<5).map { Double($0) * Self.frame }
        #expect(run(frames.enumerated().map { ($1, $1 + ($0 == 2 ? 0.009 : 0.001)) }) == [true, true, false, false, true])
    }

    @Test func keepsMovingHoweverBusy() {
        // 每一帧都晚：歇是会歇，但不能停在那里不动
        let drawn = run((0..<30).map { (Double($0) * Self.frame * 2, Double($0) * Self.frame * 2 + 0.012) })
        #expect(drawn.filter { $0 }.count == 10)
    }

    @Test func rowsComeOneAtATimeFromTheCurrentOne() {
        let order = (0..<40).map { LyricBuild.order(of: $0, around: 10) }
        #expect(order[10] == 0)
        #expect(order[9] == 1 && order[11] == 2 && order[8] == 3 && order[12] == 4)
        let seen = order.filter { $0 != Int.max }
        #expect(Set(seen).count == seen.count)
        #expect(seen.sorted() == Array(0..<seen.count))
        #expect(order[6] == Int.max)
    }
}
