import Foundation
import Observation

/// 放校准的声音，测试里换成假的
protocol HeadFitPlaying: Sendable {
    func play(_ sound: HeadFitSound) async throws
    func show(_ sound: HeadFitSound) async
    /// 来电、换设备把声音停了才返回，取消时也返回
    func untilStopped() async
    func stop() async
}

/// 方位校准：一次一次地拖和答，答完自动算出来存好。戴着耳机自己拖，不用麦克风
@Observable
final class HeadFitModel {
    enum Phase: Equatable {
        case ready
        case dragging(HeadFitRound)
        case done(HeadFitResult)
        /// 声音中断了，和听得准不准无关
        case stopped
    }

    private(set) var phase = Phase.ready
    /// 滑块现在在哪里
    private(set) var place = 0.0
    /// 拖过才能回答
    private(set) var hasMoved = false
    /// 前面几次答的，真表示左边
    private(set) var answers: [Bool] = []
    @ObservationIgnored private var rounds = HeadFitRounds()
    @ObservationIgnored private var playing: Task<Void, Never>?
    @ObservationIgnored private var tell: AsyncStream<HeadFitSound>.Continuation?
    @ObservationIgnored private let makeDeck: () -> any HeadFitPlaying

    init(makeDeck: @escaping () -> any HeadFitPlaying = { HeadFitDeck() }) { self.makeDeck = makeDeck }

    /// 正在拖的这一次
    var round: HeadFitRound? { if case .dragging(let round) = phase { round } else { nil } }
    var isDragging: Bool { round != nil }

    /// `prepare` 把正在放的歌停下，拿到声音的使用权
    func start(prepare: @escaping () async -> Bool) {
        guard !isDragging else { return }
        rounds = HeadFitRounds()
        answers = []
        guard let first = rounds.now else { return }
        let (sounds, tell) = AsyncStream.makeStream(of: HeadFitSound.self, bufferingPolicy: .bufferingNewest(1))
        self.tell = tell
        begin(first)
        let before = playing, deck = makeDeck()
        playing = Task { [weak self] in
            // 上一次的声音还在收尾，等它停了再放，不然会叠在一起
            await before?.value
            if await prepare(), !Task.isCancelled, (try? await deck.play(HeadFitSound(first, at: 0))) != nil {
                await withTaskGroup(of: Void.self) { group in
                    group.addTask { for await sound in sounds { await deck.show(sound) } }
                    group.addTask { await deck.untilStopped() }
                    await group.next()
                    group.cancelAll()
                }
            }
            await deck.stop()
            if !Task.isCancelled { self?.end(.stopped) }
        }
    }

    private func begin(_ round: HeadFitRound) {
        (phase, place, hasMoved) = (.dragging(round), 0, false)
        tell?.yield(HeadFitSound(round, at: 0))
    }

    private func end(_ phase: Phase) {
        self.phase = phase
        playing?.cancel()
        tell = nil
    }

    func drag(to place: Double) {
        guard let round else { return }
        (self.place, hasMoved) = (place, true)
        tell?.yield(HeadFitSound(round, at: place))
    }

    /// 拖好了，听着在左边或者右边。最后一次答完时返回头有多大
    func answer(isLeft: Bool) -> Float? {
        guard isDragging, hasMoved else { return nil }
        rounds.answer(at: place, isLeft: isLeft)
        answers.append(isLeft)
        if let next = rounds.now {
            begin(next)
            return nil
        }
        guard let result = rounds.result else { return nil }
        end(.done(result))
        if case .fitted(let head) = result { return head }
        return nil
    }

    /// 耳机断开后声音会改从扬声器出来，要停
    func lose() { if isDragging { end(.stopped) } }

    /// 点了取消，或者离开了这一页；调到一半的不算，调完的留着
    func cancel() { if isDragging { end(.ready) } }
}
