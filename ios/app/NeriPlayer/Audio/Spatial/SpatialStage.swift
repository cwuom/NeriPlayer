import Foundation
import os
import Synchronization

/// 由应用渲染的空间音频：在自己的队列里另外解码一份，提前按摆法算成两只耳朵听到的，音频线程取现成的。
///
/// 系统给的声音处理环节一次最多看到 4096 帧，不能往后多读，在那里现算就会晚十分之一秒，首尾还接不上。
/// 交给系统铺开的走 `SpatialBed`
nonisolated final class SpatialStage: @unchecked Sendable {
    private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "spatial")
    private static let chunk = 4096
    /// 少于这么多秒就补满，处理器一次干完睡得更久
    private static let low = 1.2
    private static let tick = 0.4
    /// 这么多次都没有往前放，就先歇着
    private static let patience = 12
    /// 两边差这么多帧以内听不出来，不用重新算
    private static let tolerance = 64
    /// 改了设置以后，离正在放的地方多远开始换成新的，要够后台算完
    private static let margin = 0.2

    private let core: OpaquePointer
    private let feed: VocalFeed
    private let source: SongSource
    private let knobs: SpatialKnobs
    private let rate: Int
    private let seconds: Double
    private let placement: @Sendable () -> Data?
    private let onUnfit: @Sendable () -> Void
    private let queue = DispatchQueue(label: "moe.ouom.neriplayer.spatial", qos: .userInitiated)
    private let allowed = Atomic<Bool>(true)
    private let matches = Atomic<Bool>(true)
    /// 播放器放这种格式时跳转以后，说的位置可能和实际放的差一点
    private let mayMissJumps = Atomic<Bool>(false)
    /// 位置是在第几次换地方以后核对的
    private let checked = Atomic<Int>(-1)
    private let isRetired = Atomic<Bool>(false)

    // 下面这些只在 queue 上用
    private var decoder: SongDecoder?
    private var timer: (any DispatchSourceTimer)?
    private var music = [Float](repeating: 0, count: SpatialStage.chunk * 2)
    /// 接下来从哪一帧解码，放完了是空的
    private var next: Int64?
    /// 播放器放的第 n 帧是解码出来的第 n + shift 帧
    private var shift: Int64 = 0
    private var last = (ms: Int64(-1), ticks: 0)
    private var isBroken = false
    private var version = 0
    /// 没有的话是原样铺开
    private var hasMap = false

    /// 采样率太高时返回空。`placement` 给出摆法，没有就原样铺开。`onUnfit` 在放起来才发现用不了时调用，不在主线程
    init?(source: SongSource, rate: Int, seconds: Double, feed: VocalFeed, knobs: SpatialKnobs, placement: @escaping @Sendable () -> Data?, onUnfit: @escaping @Sendable () -> Void) {
        guard (32_000...96_000).contains(rate) else { return nil }
        core = neri_spatial_stage_create()
        (self.source, self.rate, self.seconds, self.feed, self.knobs, self.placement, self.onUnfit) = (source, rate, seconds, feed, knobs, placement, onUnfit)
    }

    deinit {
        timer?.cancel()
        neri_spatial_stage_destroy(core)
    }

    // MARK: 音频线程

    /// 声音上一次真的跳了是第几次换地方，是不是跳到开头。从头放总是对得上，不用等核对
    private var landing = (turn: -1, isStart: true)

    /// `channels` 是左右两个声道，来的时候是原来的声音
    func play(in sound: OpaquePointer, channels: UnsafePointer<UnsafeMutablePointer<Float>>, stride: Int, frames: Int, at frame: Int64) {
        if feed.landed != landing.turn { landing = (feed.landed, frame < Int64(rate)) }
        // 后台来核对之前声音就到了，核对好以前放原来的，不然先放错地方的一小段，再跳回来
        let isPlaced = landing.isStart || !mayMissJumps.load(ordering: .relaxed) || checked.load(ordering: .acquiring) >= landing.turn
        neri_sound_spread(sound, core, frame, isPlaced && allowed.load(ordering: .relaxed) && matches.load(ordering: .relaxed), channels, Int32(stride), Int32(frames))
    }

    /// 换地方以后等核对的那一小会儿虽然放着原来的，也算，免得音效来回切
    var isSpreading: Bool { allowed.load(ordering: .relaxed) && matches.load(ordering: .relaxed) }

    // MARK: 主线程

    /// 变调、卡拉 OK 和模组的效果链要拿原来的声音去算，开着时放原来的声音
    func set(isAllowed: Bool) { allowed.store(isAllowed, ordering: .relaxed) }

    /// 正在放的这首刚算好摆法，接着用上，声音不断。已经备好的几秒照放
    func place() {
        queue.async { [self] in if decoder != nil { adopt() } }
    }

    /// 开始放、跳转、接上下一首时叫一声
    func wake() {
        queue.async { [self] in
            last.ticks = 0
            if timer == nil {
                let made = DispatchSource.makeTimerSource(queue: queue)
                made.schedule(deadline: .now() + Self.tick, repeating: Self.tick, leeway: .milliseconds(80))
                made.setEventHandler { [weak self] in self?.step() }
                made.resume()
                timer = made
            }
            step()
        }
    }

    /// 等后台把这一轮做完，返回从正在放的地方往后备好了多少秒。测试用
    @discardableResult
    func settle() -> Double {
        queue.sync {
            var begin: Int64 = 0
            let now = feed.positionMs * Int64(rate) / 1000, ready = neri_spatial_stage_ready(core, &begin)
            return now < begin ? 0 : Double(ready - now) / Double(rate)
        }
    }

    /// 用上摆法了没有
    var hasMapForTesting: Bool { queue.sync { hasMap } }

    /// 备到了播放器的第几帧
    var endForTesting: Int64 {
        queue.sync {
            var begin: Int64 = 0
            return neri_spatial_stage_ready(core, &begin)
        }
    }

    /// 这首歌换掉了。正在淡出的那一点已经备好，不再等下载
    func retire() { isRetired.store(true, ordering: .relaxed) }

    // MARK: 后台

    private func step() {
        let ms = feed.positionMs, now = ms * Int64(rate) / 1000
        last = (ms, ms == last.ms ? last.ticks + 1 : 0)
        if last.ticks > Self.patience || isBroken {
            timer?.cancel()
            timer = nil
            return
        }
        let actual = feed.sampleRate
        if actual > 0, actual != rate { return fail("the player runs at \(actual), not \(rate)") }
        do {
            try open()
            try check(at: now)
            season(at: now)
            try fill(from: now)
        } catch SongDecoder.Trouble.interrupted, SongDecoder.Trouble.unreachable {
            // 还没下载到，或者跳到别处了，下次从同一个地方接着来
        } catch { fail(errorTrail(error)) }
    }

    private func fail(_ reason: String) {
        Self.log.error("back to stereo: \(reason, privacy: .public)")
        isBroken = true
        onUnfit()
    }

    private func open() throws {
        guard decoder == nil else { return }
        let made = try SongDecoder(source, rate: rate) { [weak self] in
            guard let self else { return true }
            return self.isRetired.load(ordering: .relaxed) || self.feed.turn != self.turn
        }
        adopt()
        guard neri_spatial_stage_open(core, Double(rate)) else { throw SongDecoder.Trouble.unsupported }
        mayMissJumps.store(made.mayMissJumps, ordering: .relaxed)
        decoder = made
    }

    private func adopt() {
        guard !hasMap, let map = SpatialFacts.usable(placement(), for: seconds) else { return }
        hasMap = map.withUnsafeBytes { bytes in neri_spatial_stage_place(core, bytes.bindMemory(to: UInt8.self).baseAddress!, Int32(bytes.count)) }
    }

    /// 等下载时又换了地方就不等了
    private var turn = 0

    /// 拿播放器放出来的一小段核对位置：没有精确时长的文件，跳转以后能差出大半秒
    private func check(at now: Int64) throws {
        turn = feed.turn
        guard let decoder, let probe = feed.takeProbe() else { return }
        turn = probe.turn
        let match = try DecoderMatch.find(probe, in: decoder, rate: rate)
        feed.settle(match, turn: probe.turn)
        // 对不上时放原来的声音，等下一次跳转再核对
        if case .lost = match { matches.store(false, ordering: .relaxed) }
        guard case .shift(let found) = match else { return }
        if abs(found - shift) > Self.tolerance {
            Self.log.notice("player and decoder differ by \(found) frames")
            // 已经算到结尾的也要照新的位置重来。先扔掉备错的，再说核对过了
            (shift, isFinished) = (found, false)
            next = neri_spatial_stage_move(core, now, shift)
        }
        matches.store(true, ordering: .relaxed)
        checked.store(probe.turn, ordering: .releasing)
    }

    /// 已经备好的也按新的设置重新算，不用等它放完
    private func season(at now: Int64) {
        guard let (taste, latest) = knobs.read(after: version) else { return }
        version = latest
        neri_spatial_stage_season(core, taste)
        let from = neri_spatial_stage_redo(core, now + Int64(Self.margin * Double(rate)), shift)
        if from >= 0 { (next, isFinished) = (from, false) }
    }

    private func fill(from now: Int64) throws {
        guard let decoder else { return }
        var begin: Int64 = 0
        let ready = neri_spatial_stage_ready(core, &begin)
        let isElsewhere = next == nil && !isFinished || now < begin || now > ready
        guard isElsewhere || Double(ready - now) < Self.low * Double(rate) else { return }
        if isElsewhere {
            next = neri_spatial_stage_move(core, now, shift)
            isFinished = false
        }
        while let at = next, neri_spatial_stage_ready(core, &begin) < now + neri_spatial_stage_room(core) {
            let count = try music.withUnsafeMutableBufferPointer { try decoder.read(from: at + shift, count: Self.chunk, into: $0.baseAddress!) }
            neri_spatial_stage_push(core, music, Int32(count))
            next = at + Int64(count)
            if count < Self.chunk {
                neri_spatial_stage_finish(core)
                (next, isFinished) = (nil, true)
            }
        }
    }

    /// 已经算到了歌的结尾
    private var isFinished = false
}
