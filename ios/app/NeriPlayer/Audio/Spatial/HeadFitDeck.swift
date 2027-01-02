import AVFoundation
import os

/// 方位校准现在该放的：哪一边，当作头有多大；每 2% 一档，拖得再快也只换这么多次
nonisolated struct HeadFitSound: Equatable, Sendable {
    private static let step = 0.02
    let isOnLeft: Bool
    let size: Double

    init(_ round: HeadFitRound, at place: Double) {
        isOnLeft = round.isOnLeft
        size = (round.size(at: place) / Self.step).rounded() * Self.step
    }

    /// 左右交错，首尾相接。内存不够时为空
    func samples(frames: Int) -> [Float]? {
        var left = [Float](repeating: 0, count: frames * 2)
        guard neri_spatial_beside_ear(size, &left, Int32(frames), Int32(HeadFitLoop.rate)) else { return nil }
        if !isOnLeft { for frame in 0..<frames { left.swapAt(frame * 2, frame * 2 + 1) } }
        return left
    }
}

/// 一直循环的一段声音，换成另一段时从同一个位置淡着换，不会断
nonisolated struct HeadFitLoop: Sendable {
    static let rate = 48_000.0
    static let frames = 65_536
    /// 约 20 毫秒
    static let fade = 1_024
    private var now: [Float]?
    private var next: [Float]?
    /// 还在淡着换的时候又来了新的，换完再轮到它
    private var later: [Float]?
    private var frame = 0
    private var faded = 0

    mutating func turn(to samples: [Float]) { if next == nil { next = samples } else { later = samples } }

    mutating func play(_ count: Int, put: (_ frame: Int, _ left: Float, _ right: Float) -> Void) {
        for index in 0..<count {
            var left: Float = 0, right: Float = 0
            func add(_ samples: [Float], _ share: Float) {
                left += samples[frame * 2] * share
                right += samples[frame * 2 + 1] * share
            }
            let share = Float(faded) / Float(Self.fade)
            if let now { add(now, next == nil ? 1 : 1 - share) }
            if let next { add(next, share) }
            put(index, left, right)
            frame = (frame + 1) % Self.frames
            if next != nil { faded += 1 }
            if faded == Self.fade { (now, next, later, faded) = (next, later, nil, 0) }
        }
    }
}

/// 方位校准用的播放器。引擎的开关都在自己的队列里，不占主线程
actor HeadFitDeck: HeadFitPlaying {
    private let engine = AVAudioEngine()
    private let loop = OSAllocatedUnfairLock(initialState: HeadFitLoop())
    private var shown: HeadFitSound?

    func play(_ sound: HeadFitSound) throws {
        guard let format = AVAudioFormat(standardFormatWithSampleRate: HeadFitLoop.rate, channels: 2) else { return }
        let node = Self.node(format, loop)
        engine.attach(node)
        engine.connect(node, to: engine.mainMixerNode, format: format)
        show(sound)
        try engine.start()
    }

    func show(_ sound: HeadFitSound) {
        guard sound != shown, let samples = sound.samples(frames: HeadFitLoop.frames) else { return }
        shown = sound
        loop.withLock { $0.turn(to: samples) }
    }

    func stop() { engine.stop() }

    /// 来电和换设备时引擎会自己停下，原因不止一种，隔一会儿看一眼最省事
    func untilStopped() async { while engine.isRunning, (try? await Task.sleep(for: .milliseconds(300))) != nil {} }

    private nonisolated static func node(_ format: AVAudioFormat, _ loop: OSAllocatedUnfairLock<HeadFitLoop>) -> AVAudioSourceNode {
        AVAudioSourceNode(format: format) { _, _, frames, list in
            let channels = UnsafeMutableAudioBufferListPointer(list)
            guard channels.count == 2, let left = channels[0].mData?.assumingMemoryBound(to: Float.self), let right = channels[1].mData?.assumingMemoryBound(to: Float.self) else { return noErr }
            loop.withLockUnchecked { loop in
                loop.play(Int(frames)) { frame, first, second in
                    left[frame] = first
                    right[frame] = second
                }
            }
            return noErr
        }
    }
}
