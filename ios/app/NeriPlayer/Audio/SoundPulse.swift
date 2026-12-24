import Accelerate
import Foundation
import os

/// 一首歌的音量和鼓点，按歌里的时间排好。处理声音总是比听到的早一点，背景画到哪一刻就取哪一刻的。
///
/// 判断鼓点的办法和安卓一致。音频线程只尝试加锁，拿不到就丢掉这一小段
nonisolated final class SoundPulse: @unchecked Sendable {
    struct Moment { var level: Float = 0; var beat: Float = 0 }

    private struct Entry { var time = -1.0; var level: Float = 0; var beat: Float = 0 }

    private struct State {
        var entries = [Entry](repeating: Entry(), count: 1024)
        var written = 0
    }

    private static let part = 1024

    private let state = OSAllocatedUnfairLock(uncheckedState: State())

    // 下面这些只在音频线程上用
    private var rate = 48_000.0
    private var fast = 0.0
    private var slow = 0.0
    private var noise = 0.0
    private var beat = 0.0
    private var lastBeat = -1.0
    private var last = -1.0

    func prepare(sampleRate: Double) { rate = sampleRate }

    func process(channels: UnsafePointer<UnsafeMutablePointer<Float>>, count: Int, stride: Int, frames: Int, at start: Double) {
        guard start.isFinite else { return }
        for from in Swift.stride(from: 0, to: frames, by: Self.part) {
            let length = min(Self.part, frames - from)
            var power: Float = 0
            for channel in 0..<count {
                var mean: Float = 0
                vDSP_measqv(channels[channel] + from * stride, stride, &mean, vDSP_Length(length))
                power += mean / Float(count)
            }
            add(level: Double(power.isFinite ? min(1, power.squareRoot()) : 0), at: start + Double(from) / rate)
        }
    }

    private func add(level: Double, at time: Double) {
        let elapsed = time - last
        // 拖动过进度，重新认识这一段的响度
        if elapsed < 0 || elapsed > 1 { (fast, slow, noise, beat, lastBeat) = (0, 0, 0, 0, -1) }
        last = time
        fast = 0.5 * level + 0.5 * fast
        slow = 0.05 * level + 0.95 * slow
        let rise = max(0, fast - slow)
        noise = 0.02 * rise + 0.98 * noise
        let isBeat = rise > 3 * (noise + 1e-9) && time - lastBeat > 0.12
        if isBeat { (beat, lastBeat) = (1, time) } else if elapsed > 0, elapsed <= 1 { beat *= pow(0.9, elapsed * 60) }
        let heard = min(1, level.squareRoot() + (isBeat ? 0.08 : 0))
        state.withLockIfAvailableUnchecked { state in
            state.entries[state.written % state.entries.count] = Entry(time: time, level: Float(heard), beat: Float(beat))
            state.written += 1
        }
    }

    /// `from` 到 `time` 之间最响的一次鼓点，和 `time` 那一刻的音量
    func moment(from: Double, to time: Double) -> Moment {
        state.withLockUnchecked { state in
            var found = Moment(), later = Double.infinity, isFirst = true
            let count = state.entries.count
            for back in 1...count where back <= state.written {
                let entry = state.entries[(state.written - back) % count]
                // 时间倒着走到了上一次拖动之前
                guard entry.time < later else { break }
                later = entry.time
                guard entry.time <= time else { continue }
                if isFirst {
                    guard time - entry.time < 0.25 else { break }
                    (found.level, found.beat, isFirst) = (entry.level, entry.beat, false)
                } else {
                    guard entry.time > from else { break }
                    found.beat = max(found.beat, entry.beat)
                }
            }
            return found
        }
    }
}
