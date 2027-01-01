import Foundation
import NeriCore

/// 一首歌正在处理的声音留下最近一小段，给模组和画面去听。没有人听时音频线程什么都不拷贝
nonisolated final class SoundEar: @unchecked Sendable {
    /// 一次最多读出这么多个采样
    static let piece = Int(NeriEarPiece)

    private let ear = neri_ear_create()

    deinit { neri_ear_destroy(ear) }

    // MARK: 音频线程

    func prepare(sampleRate: Double) { neri_ear_prepare(ear, sampleRate) }

    func process(channels: UnsafePointer<UnsafeMutablePointer<Float>>, count: Int, stride: Int, frames: Int, at start: Double) {
        neri_ear_write(ear, channels, Int32(count), Int32(stride), Int32(frames), start)
    }

    // MARK: 听的一方，都在主线程上

    func listen(_ wanted: Bool) { neri_ear_listen(ear, wanted) }

    /// 最早的一段，`seconds` 是它在歌里的时刻。没有了返回空
    func read(into samples: UnsafeMutablePointer<Float>) -> (count: Int, seconds: Double, sampleRate: Int)? {
        var seconds = 0.0, rate: Int32 = 0
        let count = neri_ear_read(ear, samples, &seconds, &rate)
        return count > 0 ? (Int(count), seconds, Int(rate)) : nil
    }
}

/// 有模组或着色器在听时，隔一会儿把新的声音和播放进度交给核心去分析
final class SoundListening {
    private let ears: ModEars
    private let bridge: PlaybackBridge
    private let isPlaying: () -> Bool
    private let samples = UnsafeMutablePointer<Float>.allocate(capacity: SoundEar.piece)
    private var subscription: NeriCore.Subscription?
    private var timer: Timer?
    private weak var last: SoundEar?
    private var isWanted = false

    init(ears: ModEars, bridge: PlaybackBridge, isPlaying: @escaping () -> Bool) {
        self.ears = ears
        self.bridge = bridge
        self.isPlaying = isPlaying
        subscription = ears.observeWanted { [weak self] wanted in MainActor.assumeIsolated { self?.set(wanted.boolValue) } }
    }

    var isRunning: Bool { timer != nil }

    func set(_ isWanted: Bool) {
        self.isWanted = isWanted
        bridge.listen(isWanted)
        update()
    }

    /// 停着时没有新的声音，不用一直来看
    func update() {
        let runs = isWanted && isPlaying()
        guard runs != isRunning else { return }
        timer?.invalidate()
        timer = nil
        guard runs else { return }
        let made = Timer(timeInterval: 0.04, repeats: true) { [weak self] _ in MainActor.assumeIsolated { self?.pass() } }
        made.tolerance = 0.01
        RunLoop.main.add(made, forMode: .common)
        timer = made
    }

    private func pass() {
        guard let (ear, seconds, speed) = bridge.heard else { return }
        if ear !== last { ears.restart() }
        last = ear
        while let (count, start, rate) = ear.read(into: samples) {
            ears.hear(samples: samples, count: Int32(count), sampleRate: Int32(rate), timeUs: Int64(start * 1_000_000))
        }
        ears.moved(positionUs: Int64(seconds * 1_000_000), speed: speed)
    }
}
