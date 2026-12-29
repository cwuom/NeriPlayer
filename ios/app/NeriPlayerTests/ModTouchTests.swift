import Testing
import UIKit
@testable import NeriPlayer

/// 手指怎么动算哪一种手势
@MainActor
struct ModTouchTests {
    /// 位置由测试说了算的一根手指
    private final class Finger: UITouch {
        var spot = CGPoint.zero
        override func location(in view: UIView?) -> CGPoint { spot }
    }

    private final class Moment: UIEvent {
        var now: TimeInterval = 0
        override var timestamp: TimeInterval { now }
    }

    private final class Hand {
        let recognizer = TouchTrackRecognizer()
        private let moment = Moment()
        private(set) var found: [String] = []

        init(_ wanted: Set<String>, claims: TouchClaims? = nil, isOuter: Bool = false) {
            recognizer.wanted = wanted
            recognizer.claims = claims
            recognizer.isOuter = isOuter
            recognizer.found = { [unowned self] in found.append($0) }
        }

        func down(_ fingers: [Finger], at now: TimeInterval) {
            moment.now = now
            recognizer.touchesBegan(Set(fingers), with: moment)
        }

        func move(_ fingers: [Finger], by step: CGPoint) {
            for finger in fingers { finger.spot = CGPoint(x: finger.spot.x + step.x, y: finger.spot.y + step.y) }
            recognizer.touchesMoved(Set(fingers), with: moment)
        }

        func up(_ fingers: [Finger], at now: TimeInterval) {
            moment.now = now
            recognizer.touchesEnded(Set(fingers), with: moment)
            recognizer.reset()
        }

        /// 落下、走一段、抬起
        func stroke(fingers count: Int = 1, by step: CGPoint = .zero, from start: TimeInterval, lasting length: TimeInterval = 0.08) {
            let fingers = (0..<count).map { index in
                let finger = Finger()
                finger.spot = CGPoint(x: 100 + index * 80, y: 300)
                return finger
            }
            down(fingers, at: start)
            if step != .zero { move(fingers, by: step) }
            up(fingers, at: start + length)
        }
    }

    private static let all: Set = [
        "doubleTap", "longPress", "swipeLeft", "swipeRight", "twoFingerTap", "twoFingerSwipeUp", "twoFingerSwipeDown", "twoFingerSwipeLeft", "twoFingerSwipeRight"
    ]

    @Test func twoQuickTapsAreADoubleTap() {
        let hand = Hand(Self.all)
        hand.stroke(from: 1)
        hand.stroke(from: 1.25)
        #expect(hand.found == ["doubleTap"])
    }

    /// 第三下要重新数，不能连着算两次双击
    @Test func theThirdTapStartsOver() {
        let hand = Hand(Self.all)
        for start in [1, 1.2, 1.4] { hand.stroke(from: start) }
        #expect(hand.found == ["doubleTap"])
    }

    @Test func slowTapsAreNotADoubleTap() {
        let hand = Hand(Self.all)
        hand.stroke(from: 1)
        hand.stroke(from: 1.6)
        #expect(hand.found.isEmpty)
    }

    @Test(arguments: [
        (1, CGPoint(x: -90, y: 10), "swipeLeft"), (1, CGPoint(x: 90, y: -20), "swipeRight"), (2, CGPoint(x: 0, y: -100), "twoFingerSwipeUp"),
        (2, CGPoint(x: 8, y: 100), "twoFingerSwipeDown"), (2, CGPoint(x: -100, y: 0), "twoFingerSwipeLeft"), (2, CGPoint(x: 100, y: 0), "twoFingerSwipeRight"), (2, .zero, "twoFingerTap")
    ])
    func directionsAreToldApart(fingers: Int, step: CGPoint, kind: String) {
        let hand = Hand(Self.all)
        hand.stroke(fingers: fingers, by: step, from: 1)
        #expect(hand.found == [kind])
    }

    /// 上下滚动歌词、滑得太短、三根手指都不算
    @Test(arguments: [(1, CGPoint(x: 10, y: -200)), (1, CGPoint(x: 40, y: 0)), (2, CGPoint(x: 0, y: 40)), (3, CGPoint(x: 0, y: -200))])
    func otherMovesAreLeftAlone(fingers: Int, step: CGPoint) {
        let hand = Hand(Self.all)
        hand.stroke(fingers: fingers, by: step, from: 1)
        #expect(hand.found.isEmpty)
    }

    /// 只告诉模组它要的那几种
    @Test func onlyWantedKindsAreTold() {
        let hand = Hand(["swipeRight"])
        hand.stroke(by: CGPoint(x: -90, y: 0), from: 1)
        #expect(hand.found.isEmpty)
    }

    /// 落在封面上的手指，外面的播放页不再认一遍
    @Test func theOuterAreaSkipsClaimedFingers() {
        let claims = TouchClaims(), cover = Hand(Self.all, claims: claims), page = Hand(Self.all, claims: claims, isOuter: true)
        let finger = Finger()
        cover.down([finger], at: 1)
        page.down([finger], at: 1)
        cover.move([finger], by: CGPoint(x: -90, y: 0))
        page.recognizer.touchesMoved([finger], with: Moment())
        page.up([finger], at: 1.1)
        cover.up([finger], at: 1.1)
        #expect(cover.found == ["swipeLeft"])
        #expect(page.found.isEmpty)
    }

    @Test func holdingStillIsALongPress() async throws {
        let hand = Hand(Self.all), finger = Finger()
        hand.down([finger], at: 1)
        // 机器忙的时候计时器会晚到，等到它出现为止
        for _ in 0..<100 where hand.found.isEmpty { try await Task.sleep(for: .milliseconds(50)) }
        hand.up([finger], at: 1.7)
        #expect(hand.found == ["longPress"])
    }

    @Test func movingCancelsTheLongPress() async throws {
        let hand = Hand(Self.all), finger = Finger()
        hand.down([finger], at: 1)
        hand.move([finger], by: CGPoint(x: 0, y: 30))
        try await Task.sleep(for: .milliseconds(700))
        #expect(hand.found.isEmpty)
    }
}
