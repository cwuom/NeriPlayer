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
        var frame: Int64
        var samples: [Float]
    }

    private enum ProbeStage { static let wanted = 0, filling = 1, ready = 2, settled = 3 }
    static let probeFrames = 4096

    private struct Shared {
        /// 握着文件的映射。换掉的也留到这首歌结束，免得在音频线程上释放
        var stores: [VocalStore] = []
        var track = NeriVocalTrack()
        /// 分离用的文件和播放器各自解码，个别格式会差几个采样
        var shift: Int64 = 0
    }

    private let target: VocalTarget
    private let shared = OSAllocatedUnfairLock(uncheckedState: Shared())
    private let playheadMs = Atomic<Int64>(0)
    /// 刚要求跳到的位置。真正跳过去之前，按它而不是旧位置准备
    private let pinnedMs = Atomic<Int64>(-1)
    private let tapRate = Atomic<Int64>(0)
    private let stage = Atomic<Int>(ProbeStage.wanted)

    // 下面这些只在音频线程上用；探针的内容在交接之后归分离线程
    private let mixer = neri_vocal_mixer_create()
    private var gains: NeriVocalGains
    private var track = NeriVocalTrack()
    private var shift: Int64 = 0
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

    /// 在变速和音效之前调用，`time` 是这一段在原曲里的位置
    func process(channels: UnsafePointer<UnsafeMutablePointer<Float>>, count: Int, stride: Int, frames: Int, time: CMTimeRange) {
        // 跳转刚发生时系统会送来没有长度的静音
        guard time.start.isNumeric, time.duration.isNumeric, time.duration.value > 0 else { return }
        let measured = Int64((time.start.seconds * rate + 0.001).rounded(.down))
        // 连着的几段用自己数的位置，免得时间换算来回抖一个采样
        if expected < 0 || abs(measured - expected) > Int64(rate / 500) {
            expected = measured
            stage.store(ProbeStage.wanted, ordering: .relaxed)
        }
        let frame = expected
        expected += Int64(frames)
        let now = Int64(Double(frame) * 1000 / rate)
        playheadMs.store(now, ordering: .relaxed)
        let pinned = pinnedMs.load(ordering: .relaxed)
        if pinned >= 0, abs(pinned - now) < 1000 { pinnedMs.store(-1, ordering: .relaxed) }
        target.read(into: &gains)
        if gains.enabled { capture(channels[0], stride: stride, frames: frames, at: frame) }
        if let latest = shared.withLockIfAvailableUnchecked({ ($0.track, $0.shift) }) { (track, shift) = latest }
        guard track.count > 0 else {
            var silent = NeriVocalTrack(samples: nil, done: nil, count: 0, window: 1, hop: 1, ratio: 1)
            _ = neri_vocal_mixer_process(mixer, &silent, -1, gains, channels, Int32(count), Int32(stride), Int32(frames))
            return
        }
        _ = neri_vocal_mixer_process(mixer, &track, frame + shift, gains, channels, Int32(count), Int32(stride), Int32(frames))
    }

    private func capture(_ samples: UnsafeMutablePointer<Float>, stride: Int, frames: Int, at frame: Int64) {
        var now = stage.load(ordering: .relaxed)
        if now == ProbeStage.wanted {
            probeFrame = frame
            probeCount = 0
            now = ProbeStage.filling
            stage.store(now, ordering: .relaxed)
        }
        guard now == ProbeStage.filling else { return }
        let count = min(frames, Self.probeFrames - probeCount)
        for index in 0..<count { probe[probeCount + index] = samples[index * stride] }
        probeCount += count
        if probeCount == Self.probeFrames { stage.store(ProbeStage.ready, ordering: .releasing) }
    }

    // MARK: 其他线程

    /// 接下来要从哪里放
    var positionMs: Int64 {
        let pinned = pinnedMs.load(ordering: .relaxed)
        return pinned >= 0 ? pinned : playheadMs.load(ordering: .relaxed)
    }

    func pin(_ ms: Int64) { pinnedMs.store(max(0, ms), ordering: .relaxed) }

    /// 跳转完成。还没放出声的话，位置就停在目标上
    func land() {
        let pinned = pinnedMs.exchange(-1, ordering: .relaxed)
        if pinned >= 0 { playheadMs.store(pinned, ordering: .relaxed) }
    }

    /// 音频线程实际用的采样率，还没开始放时是 0
    var sampleRate: Int { Int(tapRate.load(ordering: .relaxed)) }

    func attach(_ store: VocalStore) {
        shared.withLockUnchecked { state in
            state.stores.append(store)
            state.track = store.track
            state.shift = 0
        }
        stage.store(ProbeStage.wanted, ordering: .relaxed)
    }

    /// 从 `ms` 起的一小段人声是不是都有了
    func covers(_ ms: Int64, seconds: Double) -> Bool {
        shared.withLockUnchecked { state in
            guard let store = state.stores.last else { return false }
            let rate = Double(store.layout.rate * store.layout.ratio)
            return neri_vocal_track_covers(&state.track, Int64(Double(ms) / 1000 * rate), Int64(seconds * rate))
        }
    }

    var needsProbe: Bool { stage.load(ordering: .relaxed) != ProbeStage.settled }

    func takeProbe() -> Probe? {
        guard stage.load(ordering: .acquiring) == ProbeStage.ready else { return nil }
        return Probe(frame: probeFrame, samples: Array(UnsafeBufferPointer(start: probe, count: Self.probeFrames)))
    }

    /// `shift` 为空表示这一段太安静，看不出来，再要一段
    func settle(shift: Int64?) {
        if let shift { shared.withLockUnchecked { $0.shift = shift } }
        _ = stage.compareExchange(expected: ProbeStage.ready, desired: shift == nil ? ProbeStage.wanted : ProbeStage.settled, ordering: .relaxed)
    }
}
