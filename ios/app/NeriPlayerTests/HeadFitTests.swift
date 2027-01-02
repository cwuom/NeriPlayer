import Foundation
@testable import NeriPlayer
import Synchronization
import Testing

/// 方位校准：一次一次怎么出题，答完怎么算，声音怎么放和怎么停
struct HeadFitTests {
    /// 每次都觉得声音在两耳的距离是普通头的 `sizes[i]` 倍时正好。`mistakes` 是第几次听错了边
    private func finish(_ sizes: [Double], mistakes: Set<Int> = []) throws -> HeadFitResult? {
        var rounds = HeadFitRounds(), times = 0
        while let round = rounds.now {
            try #require(times < 12)
            let size = sizes[round.number - 1], place = (size - round.sizes.lowerBound) / (round.sizes.upperBound - round.sizes.lowerBound)
            rounds.answer(at: place, isLeft: round.isOnLeft != mistakes.contains(times))
            times += 1
        }
        return rounds.result
    }

    private func head(_ result: HeadFitResult?) -> Float? { if case .fitted(let head) = result { head } else { nil } }

    @Test func aSteadyListenerGetsTheirOwnHead() throws {
        #expect(try finish([1, 1, 1, 1]) == .fitted(1))
        let small = try #require(head(try finish([0.92, 0.94, 0.92, 0.94]))), big = try #require(head(try finish([1.1, 1.06, 1.1, 1.06])))
        #expect((0.92...0.94).contains(small) && (1.06...1.09).contains(big))
        #expect(try finish([1.4, 1.4, 1.4, 1.4]) == .fitted(1.15) && finish([0.5, 0.5, 0.5, 0.5]) == .fitted(0.85), "再怎么拖也只到一成半")
    }

    /// 差得越多越可能只是没听准，越往普通大小收；差得太多就不改
    @Test func anUnsteadyListenerChangesLess() throws {
        let steady = try #require(head(try finish([1.1, 1.1, 1.1, 1.1]))), loose = try #require(head(try finish([0.9, 1.3, 0.9, 1.3])))
        #expect(loose > 1 && loose < steady)
        #expect(try finish([0.5, 1.5, 0.5, 1.5]) == .unsteady)
    }

    @Test func hearingTheWrongSideOnceRepeatsTheRoundAndTwiceMeansReversed() throws {
        #expect(try finish([1, 1, 1, 1], mistakes: [1]) == .fitted(1))
        #expect(try finish([1, 1, 1, 1], mistakes: [0, 2]) == .reversed)
    }

    /// 左右各两次，次序和滑块的范围每次都变，只能靠听
    @Test func theRoundsCannotBeGuessed() {
        var orders = Set<[Bool]>()
        for _ in 0..<60 {
            var rounds = HeadFitRounds(), sides: [Bool] = []
            while let round = rounds.now {
                sides.append(round.isOnLeft)
                #expect(round.sizes.lowerBound <= 0.25 && round.sizes.upperBound >= 1.5)
                rounds.answer(at: 0.5, isLeft: round.isOnLeft)
            }
            #expect(sides.count { $0 } == 2 && sides.count == 4)
            orders.insert(sides)
        }
        #expect(orders.count > 3)
    }

    private func round(isOnLeft: Bool) -> HeadFitRound { HeadFitRound(number: 1, isOnLeft: isOnLeft, sizes: 0...2) }

    @Test func theSoundMovesToOneEarAndTheOtherSideIsItsMirror() throws {
        let left = try #require(HeadFitSound(round(isOnLeft: true), at: 0.5).samples(frames: 16_384)), right = try #require(HeadFitSound(round(isOnLeft: false), at: 0.5).samples(frames: 16_384))
        let middle = try #require(HeadFitSound(round(isOnLeft: true), at: 0).samples(frames: 16_384))
        func loud(_ sound: [Float], _ ear: Int) -> Float { stride(from: ear, to: sound.count, by: 2).reduce(0) { $0 + sound[$1] * sound[$1] } }
        #expect(loud(left, 0) > 0 && left.allSatisfy { abs($0) < 1 })
        #expect(stride(from: 0, to: left.count, by: 2).allSatisfy { left[$0] == right[$0 + 1] && left[$0 + 1] == right[$0] })
        /// 右耳比左耳晚听到多少个采样
        func later(_ sound: [Float]) -> Int {
            (-60...60).max { one, other in
                func alike(_ lag: Int) -> Float { stride(from: 200, to: sound.count - 200, by: 2).reduce(0) { $0 + sound[$1] * sound[$1 + 2 * lag + 1] } }
                return alike(one) < alike(other)
            }!
        }
        #expect(abs(later(middle)) <= 1 && (20...32).contains(later(left)), "没拖时两只耳朵同时听到，拖了左耳先听到")
        #expect(HeadFitSound(round(isOnLeft: true), at: 0.5).samples(frames: 1_000) == nil)
        #expect(HeadFitSound(round(isOnLeft: true), at: 0.5) == HeadFitSound(round(isOnLeft: true), at: 0.502), "差一点点不用重新算")
    }

    /// 换的时候淡着换，没有一跳；正换着又来了几个，只留最后一个
    @Test func changingTheSoundIsSmooth() {
        var loop = HeadFitLoop(), heard: [Float] = []
        func flat(_ value: Float) -> [Float] { [Float](repeating: value, count: HeadFitLoop.frames * 2) }
        func play(_ count: Int) { loop.play(count) { _, left, _ in heard.append(left) } }
        play(100)
        #expect(heard.allSatisfy { $0 == 0 })
        loop.turn(to: flat(1))
        play(500)
        loop.turn(to: flat(0.2))
        loop.turn(to: flat(-1))
        play(3 * HeadFitLoop.fade)
        #expect(heard.last == -1 && heard.max() == 1)
        #expect(zip(heard, heard.dropFirst()).allSatisfy { abs($0 - $1) <= 2.01 / Float(HeadFitLoop.fade) })
    }

    @MainActor private func wait(_ what: Comment, _ location: SourceLocation = #_sourceLocation, until condition: () -> Bool) async throws {
        for _ in 0..<400 {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        Issue.record("没等到：\(what)", sourceLocation: location)
    }

    /// 假的播放器：记下放了什么，要它停就停
    private final class Deck: HeadFitPlaying, Sendable {
        let log = Mutex<[String]>([])
        let isCut = Mutex(false)
        let refuses: Bool
        init(refuses: Bool = false) { self.refuses = refuses }

        func play(_ sound: HeadFitSound) async throws {
            if refuses { throw CancellationError() }
            log.withLock { $0.append("play") }
        }

        func show(_ sound: HeadFitSound) async { log.withLock { $0.append("\(sound.isOnLeft) \(sound.size)") } }
        func untilStopped() async { while !isCut.withLock({ $0 }), (try? await Task.sleep(for: .milliseconds(5))) != nil {} }
        func stop() async { log.withLock { $0.append("stop") } }
        func has(_ entry: String) -> Bool { log.withLock { $0.contains(entry) } }
    }

    @MainActor private func play(_ fit: HeadFitModel, isWrong: Bool = false) -> Float? {
        for _ in 0..<12 {
            guard let round = fit.round else { return nil }
            fit.drag(to: (1.1 - round.sizes.lowerBound) / (round.sizes.upperBound - round.sizes.lowerBound))
            if let head = fit.answer(isLeft: round.isOnLeft != isWrong) { return head }
        }
        return nil
    }

    @MainActor @Test func theWholeRunGivesAHeadAndStopsTheSound() async throws {
        let deck = Deck(), fit = HeadFitModel { deck }
        fit.start { true }
        try await wait("放起来") { deck.has("play") }
        #expect(fit.isDragging && !fit.hasMoved && fit.answer(isLeft: true) == nil && fit.answers.isEmpty, "没拖过不能答")
        let head = try #require(play(fit))
        #expect(abs(head - 1.1) < 0.02 && fit.phase == .done(.fitted(head)) && fit.answers.count == 4)
        try await wait("停下来") { deck.has("stop") }
        fit.cancel()
        #expect(fit.phase == .done(.fitted(head)), "离开这一页，结果还在")
    }

    @MainActor @Test func draggingChangesTheSound() async throws {
        let deck = Deck(), fit = HeadFitModel { deck }
        fit.start { true }
        try await wait("放起来") { deck.has("play") }
        let round = try #require(fit.round)
        fit.drag(to: 1)
        try await wait("换成拖到的") { deck.has("\(round.isOnLeft) \(HeadFitSound(round, at: 1).size)") }
        fit.cancel()
        #expect(fit.phase == .ready)
        try await wait("停下来") { deck.has("stop") }
    }

    /// 拿不到声音、来电、拔了耳机，都说声音中断了，不说没听准
    @MainActor @Test func aLostSoundIsNotAResult() async throws {
        let refused = HeadFitModel { Deck() }, broken = HeadFitModel { Deck(refuses: true) }, deck = Deck(), cut = HeadFitModel { deck }, unplugged = HeadFitModel { Deck() }
        refused.start { false }
        broken.start { true }
        cut.start { true }
        unplugged.start { true }
        try await wait("放起来") { deck.has("play") }
        deck.isCut.withLock { $0 = true }
        unplugged.lose()
        #expect(unplugged.phase == .stopped)
        try await wait("都停下") { [refused, broken, cut].allSatisfy { $0.phase == .stopped } }
        #expect(play(cut) == nil && deck.has("stop"))
        // 还能再来一次
        refused.start { true }
        #expect(refused.isDragging && refused.answers.isEmpty)
        refused.cancel()
    }

    @MainActor @Test func reversedEarphonesChangeNothing() async throws {
        let fit = HeadFitModel { Deck() }
        fit.start { true }
        #expect(play(fit, isWrong: true) == nil && fit.phase == .done(.reversed))
    }
}
