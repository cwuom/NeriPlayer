import CoreMedia
import Foundation
import os
import Synchronization

/// 两路响度的目标值，界面改、音频线程读
nonisolated final class VocalTarget: Sendable {
    private let state = OSAllocatedUnfairLock(uncheckedState: NeriVocalGains(enabled: false, vocal: 1, accompaniment: 1))

    func set(_ gains: NeriVocalGains) { state.withLockUnchecked { $0 = gains } }

    /// 拿不到锁就沿用旧值，绝不等待
    func read(into gains: inout NeriVocalGains) { if let latest = state.withLockIfAvailableUnchecked({ $0 }) { gains = latest } }

    var gains: NeriVocalGains { state.withLockUnchecked { $0 } }
}

/// 一首歌在音频线程和分离线程之间的交接处：这边报告放到哪里，那边交来算好的人声
nonisolated final class VocalFeed: @unchecked Sendable {
    /// 拿来核对位置的一小段原声
    struct Probe {
        /// 第几次换地方以后取的。之后又换过的话，核对出来的结果就作废
        var turn: Int
        var frame: Int64
        var samples: [Float]
    }

    private enum ProbeStage { static let wanted = 0, filling = 1, ready = 2, copying = 3, settled = 4 }
    /// 取到哪一步，和这是第几次换地方以后取的，写在一个数里一起比较，这样旧的结果动不了后来取的那一段
    private static func mark(_ turn: Int, _ stage: Int) -> Int { turn << 3 | stage }
    static let probeFrames = 4096

    private struct Shared {
        /// 握着文件的映射。换掉的也留到这首歌结束，免得在音频线程上释放
        var stores: [VocalStore] = []
        var track = NeriVocalTrack()
        /// 分离用的文件和播放器各自解码，个别格式会差几个采样
        var shift: Int64 = 0
        /// 在第几次换地方以后对不上，连着几次了。又换了地方就不算数
        var misses = (turn: -1, count: 0)
        /// `shift` 是在第几次换地方以后核对出来的
        var checkedIn = -1
        /// 这首歌错开过，错多少每个地方不一样。别处的结果不能拿来用，也不能当成没错开
        var drifts = false

        /// 播放器放的和分离用的对不上。硬减会留下原唱，还多出一个错开的人声，不如先放原声
        func isLost(in turn: Int) -> Bool { misses.turn == turn && misses.count > 0 }

        /// `landed` 是现在放的这一处从第几次算起。没核对过就减人声的话，减掉的是别处的
        func isUnchecked(since landed: Int) -> Bool { drifts && checkedIn < landed }

        mutating func covers(_ ms: Int64, seconds: Double, in turn: Int) -> Bool {
            guard let store = stores.last, !isLost(in: turn) else { return false }
            let rate = Double(store.layout.rate * store.layout.ratio)
            return neri_vocal_track_covers(&track, Int64(Double(ms) / 1000 * rate), Int64(seconds * rate))
        }
    }

    /// 拿原声核对的结果
    enum Match {
        case shift(Int64)
        /// 太安静，看不出来，再要一段
        case quiet
        case lost
    }

    private let target: VocalTarget
    private let shared = OSAllocatedUnfairLock(uncheckedState: Shared())
    private let playheadMs = Atomic<Int64>(0)
    /// 刚要求跳到的位置。真正跳过去之前，按它而不是旧位置准备
    private let pinnedMs = Atomic<Int64>(-1)
    private let tapRate = Atomic<Int64>(0)
    private let stage = Atomic<Int>(mark(0, ProbeStage.wanted))
    /// 换过几次地方：要求跳转、跳转完成、声音真的跳了、换了人声文件，都要重新核对
    private let turns = Atomic<Int>(0)
    /// 空间音频也要核对位置，没开人声分离时照样取一小段
    private let isWatched = Atomic<Bool>(false)

    // 下面这些只在音频线程上用；探针的内容在交接之后归分离线程
    private let mixer = neri_vocal_mixer_create()
    private var gains: NeriVocalGains
    private var track = NeriVocalTrack()
    private var shift: Int64 = 0
    private var isLost = false
    private var isUnchecked = false
    /// 声音上一次真的跳了是第几次换地方。刚要求跳转时放的还是原来那里，核对过的照样算数
    private(set) var landed = 0
    private var rate = 48_000.0
    private var expected: Int64 = -1
    private let probe = UnsafeMutablePointer<Float>.allocate(capacity: probeFrames)
    private var probeFrame: Int64 = 0
    private var probeCount = 0

    init(target: VocalTarget) {
        self.target = target
        gains = target.gains
    }

    deinit {
        neri_vocal_mixer_destroy(mixer)
        probe.deallocate()
    }

    // MARK: 音频线程

    func prepare(sampleRate: Double, maxFrames: Int) {
        rate = sampleRate
        target.read(into: &gains)
        neri_vocal_mixer_prepare(mixer, sampleRate, Int32(maxFrames), gains)
        expected = -1
        tapRate.store(Int64(sampleRate), ordering: .relaxed)
    }

    /// 在变速和音效之前调用，`time` 是这一段在原曲里的位置。返回从第几帧开始，不算数的一段是空的
    @discardableResult
    func process(channels: UnsafePointer<UnsafeMutablePointer<Float>>, count: Int, stride: Int, frames: Int, time: CMTimeRange) -> Int64? {
        // 跳转刚发生时系统会送来没有长度的静音
        guard time.start.isNumeric, time.duration.isNumeric, time.duration.value > 0 else { return nil }
        let measured = Int64((time.start.seconds * rate + 0.001).rounded(.down))
        // 连着的几段用自己数的位置，免得时间换算来回抖一个采样
        if expected < 0 || abs(measured - expected) > Int64(rate / 500) {
            expected = measured
            landed = turns.wrappingAdd(1, ordering: .relaxed).newValue
        }
        let frame = expected
        expected += Int64(frames)
        let now = Int64(Double(frame) * 1000 / rate)
        playheadMs.store(now, ordering: .relaxed)
        let pinned = pinnedMs.load(ordering: .relaxed)
        if pinned >= 0, abs(pinned - now) < 1000 { pinnedMs.store(-1, ordering: .relaxed) }
        target.read(into: &gains)
        if gains.enabled || isWatched.load(ordering: .relaxed) { capture(channels[0], stride: stride, frames: frames, at: frame) }
        if let latest = shared.withLockIfAvailableUnchecked({ ($0.track, $0.shift, $0.isLost(in: turn), $0.isUnchecked(since: landed)) }) { (track, shift, isLost, isUnchecked) = latest }
        guard track.count > 0, !isLost, !isUnchecked else {
            var silent = NeriVocalTrack(samples: nil, done: nil, count: 0, window: 1, hop: 1, ratio: 1)
            _ = neri_vocal_mixer_process(mixer, &silent, -1, gains, channels, Int32(count), Int32(stride), Int32(frames))
            return frame
        }
        _ = neri_vocal_mixer_process(mixer, &track, frame + shift, gains, channels, Int32(count), Int32(stride), Int32(frames))
        return frame
    }

    private func capture(_ samples: UnsafeMutablePointer<Float>, stride: Int, frames: Int, at frame: Int64) {
        let turn = turn, filling = Self.mark(turn, ProbeStage.filling)
        var now = stage.load(ordering: .relaxed)
        if now >> 3 != turn || now == Self.mark(turn, ProbeStage.wanted) {
            // 分离线程正在抄上一段，不能边抄边改，等下一次再开始取
            guard now & 7 != ProbeStage.copying, stage.compareExchange(expected: now, desired: filling, ordering: .acquiring).exchanged else { return }
            (probeFrame, probeCount, now) = (frame, 0, filling)
        }
        guard now == filling else { return }
        let count = min(frames, Self.probeFrames - probeCount)
        for index in 0..<count { probe[probeCount + index] = samples[index * stride] }
        probeCount += count
        if probeCount == Self.probeFrames { stage.store(Self.mark(turn, ProbeStage.ready), ordering: .releasing) }
    }

    // MARK: 其他线程

    /// 接下来要从哪里放
    var positionMs: Int64 {
        let pinned = pinnedMs.load(ordering: .relaxed)
        return pinned >= 0 ? pinned : playheadMs.load(ordering: .relaxed)
    }

    func pin(_ ms: Int64) {
        pinnedMs.store(max(0, ms), ordering: .relaxed)
        // 换了地方要重新核对，在那之前先当作对得上，不然会一直等人声
        turns.wrappingAdd(1, ordering: .relaxed)
    }

    /// 跳转完成。还没放出声的话，位置就停在目标上
    func land() {
        let pinned = pinnedMs.exchange(-1, ordering: .relaxed)
        if pinned >= 0 { playheadMs.store(pinned, ordering: .relaxed) }
        // 在这之前听到的都是原来那里的
        turns.wrappingAdd(1, ordering: .relaxed)
    }

    /// 音频线程实际用的采样率，还没开始放时是 0
    var sampleRate: Int { Int(tapRate.load(ordering: .relaxed)) }

    func attach(_ store: VocalStore) {
        shared.withLockUnchecked { state in
            state.stores.append(store)
            state.track = store.track
            (state.shift, state.checkedIn, state.drifts) = (0, -1, false)
            turns.wrappingAdd(1, ordering: .relaxed)
        }
    }

    /// 关了又打开。已经认定对不上的，重新核对一次，核对好以前还是放原声
    func recheck() {
        shared.withLockUnchecked { state in
            guard state.isLost(in: turn) else { return }
            (state.checkedIn, state.drifts) = (-1, true)
            turns.wrappingAdd(1, ordering: .relaxed)
        }
    }

    /// 从 `ms` 起的一小段人声是不是都有了
    func covers(_ ms: Int64, seconds: Double) -> Bool { shared.withLockUnchecked { $0.covers(ms, seconds: seconds, in: turn) } }

    /// 从 `ms` 起的人声还没算好，值得等一等。对不上的等也没用，不算
    func lacks(_ ms: Int64, seconds: Double) -> Bool { shared.withLockUnchecked { !$0.isLost(in: turn) && !$0.covers(ms, seconds: seconds, in: turn) } }

    func watch() { isWatched.store(true, ordering: .relaxed) }

    var needsProbe: Bool { stage.load(ordering: .relaxed) != Self.mark(turn, ProbeStage.settled) }

    /// 跳走以前取的不给，核对它只会耽误新的地方。没核对完就被打断的话可以再拿一次
    func takeProbe() -> Probe? {
        let turn = turn, ready = Self.mark(turn, ProbeStage.ready)
        guard stage.compareExchange(expected: ready, desired: Self.mark(turn, ProbeStage.copying), ordering: .acquiring).exchanged else { return nil }
        defer { stage.store(ready, ordering: .releasing) }
        return Probe(turn: turn, frame: probeFrame, samples: Array(UnsafeBufferPointer(start: probe, count: Self.probeFrames)))
    }

    var isLostNow: Bool { shared.withLockUnchecked { $0.isLost(in: turn) } }

    /// 试了几次都对不上，换地方以前不再试了
    var hasGivenUp: Bool { isLostNow && !needsProbe }

    /// 换过几次地方了
    var turn: Int { turns.load(ordering: .relaxed) }

    /// `turn` 是核对的那一段在第几次换地方以后取的。核对的时候又跳走了的话，说的是原来那里，不算数
    func settle(_ match: Match, turn: Int) {
        let isDone: Bool? = shared.withLockUnchecked { state in
            guard turn == self.turn else { return nil }
            switch match {
            case .shift(let shift):
                (state.shift, state.checkedIn, state.misses) = (shift, turn, (turn, 0))
                if shift != 0 { state.drifts = true }
                return true
            case .quiet: return false
            case .lost:
                state.misses = (turn, state.isLost(in: turn) ? state.misses.count + 1 : 1)
                // 试过几次都不行就等下一次跳转，不一直白算
                return state.misses.count >= 3
            }
        }
        guard let isDone else { return }
        _ = stage.compareExchange(expected: Self.mark(turn, ProbeStage.ready), desired: Self.mark(turn, isDone ? ProbeStage.settled : ProbeStage.wanted), ordering: .releasing)
    }
}
