import Accelerate
import Foundation
import os

/// 在一条后台线程上分离人声：先算正在放的位置，再往前备一段，最后给下一首开个头。
///
/// 备够了就睡，让芯片歇着；拖进度、切歌、开关都会叫醒它
nonisolated final class VocalWorker: @unchecked Sendable {
    struct Song: Sendable {
        var token: Int64
        var source: SongSource
        var rate: Int
        var seconds: Double
        var feed: VocalFeed
    }

    struct Model: Sendable {
        var url: URL
        var files: VocalModelFiles
    }

    enum Blocker: Sendable { case format, load, storage, hot, mismatch }

    enum Phase: Equatable, Sendable {
        case off, preparing, active, catchingUp, blocked(Blocker)

        /// 开始放之前还要不要等人声。对不齐说的只是现在这里，跳到别处照样要等
        var allowsWaiting: Bool { if case .blocked(let blocker) = self { blocker == .mismatch } else { true } }
    }

    struct Report: Equatable, Sendable {
        var phase = Phase.off
        /// 每秒能算几秒的音乐，还没量过是 0
        var speed = 0.0
        /// 从现在的位置往后已经备好多少秒
        var ahead = 0.0
        /// 用的是以前存下的结果
        var reused = false
    }

    /// 发热时怎么算：每算完一段歇一样久，不让芯片一直满载
    struct Pace: Equatable, Sendable {
        var isEased = false
        /// 系统已经热到最高一级：快断了也要歇够，只备眼前要放的
        var isStrict = false

        var limit: Double { isStrict ? 20 : .infinity }

        /// `cost` 是算一秒歌要多少秒。返回空表示太热了，先不算
        static func at(_ heat: ProcessInfo.ThermalState, cost: Double) -> Pace? {
            switch heat {
            case .serious: Pace(isEased: true)
            // 歇够了还跟得上播放才值得接着算。相邻两段有重叠，实际要花的时间再多一成多
            case .critical: cost <= 0.4 ? Pace(isEased: true, isStrict: true) : nil
            default: Pace()
            }
        }

        /// 上一段算了 `work` 秒，算完已经过了 `idle` 秒，往后备好了 `ahead` 秒，还要歇多久。不大于零就是不用歇
        func rest(after work: Double, idle: Double, ahead: Double) -> Double {
            guard isEased else { return 0 }
            // 算到一半应用被挂起的话 `work` 会很长，不能照着歇
            let left = min(10, work) - idle
            // 留着十秒不动，免得歇过头断了
            return isStrict ? left : min(left, ahead - 10)
        }
    }

    private struct Desk {
        var isOn = false
        var isPlaying = false
        var isForeground = true
        var keeps = true
        var model: Model?
        var songs: [Song] = []
        /// 有任何变化就加一，正在等下载的那一步看到就放弃重来
        var turn = 0
        var isClosed = false
    }

    /// 一首歌在分离线程这边的全部状态
    private final class Session {
        let song: Song
        /// 播放器实际给出的采样率，个别格式和文件里写的不一样
        var rate: Int
        var store: VocalStore?
        var decoder: SongDecoder?
        var blocker: Blocker?
        var computed = 0
        init(_ song: Song) { (self.song, rate) = (song, song.rate) }
    }

    private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "vocal")
    /// 备到这么多秒就歇着，剩一半时再动手，芯片一次干完睡得更久
    private static let lookahead = 60.0
    /// 闲这么久就把模型从内存里放掉
    private static let idleLimit = 45.0
    /// 半小时以上的录音只留前后一段
    private static let longCount = 260
    private static let longLookahead = 1800.0

    let folder: URL
    private let onReport: @Sendable (Report) -> Void
    private let condition = NSCondition()
    private var desk = Desk()

    // 下面这些只在分离线程上用
    private var sessions: [Int64: Session] = [:]
    /// `sessions` 里的结果是照什么算的
    private var recipe: String?
    private var separator: VocalSeparator?
    private var loadFailed = false
    /// 模型连着出错几次。偶尔一次不算，比如应用正好退到后台，显卡不让用了
    private var failures = 0
    /// 连着几次要不到声音，到什么时候再要。`turn` 变了说明用户动过，马上再试
    private var outage = (count: 0, turn: -1, until: ContinuousClock.now)
    private var isFilling = true
    private var speed = 0.0
    /// 上一段算了多少秒，什么时候算完的
    private var worked = (seconds: 0.0, until: ContinuousClock.now)
    private var reported = Report()
    private var music: [Float] = []
    private var vocals: [Float] = []
    private var raw: [Float] = []

    init(folder: URL, onReport: @escaping @Sendable (Report) -> Void) {
        self.folder = folder
        self.onReport = onReport
        let thread = Thread { [weak self] in
            while let next = self?.waitForWork() { if next { autoreleasepool { self?.step() } } }
        }
        thread.name = "vocal-separation"
        thread.qualityOfService = .userInitiated
        thread.stackSize = 1 << 20
        thread.start()
    }

    func close() { change { $0.isClosed = true } }

    // MARK: 主线程来的变化

    func set(isOn: Bool, model: Model?, keeps: Bool) {
        change {
            if isOn, !$0.isOn { $0.songs.forEach { $0.feed.recheck() } }
            ($0.isOn, $0.model, $0.keeps) = (isOn, model, keeps)
        }
    }
    func set(songs: [Song]) { change { $0.songs = songs } }
    func set(isForeground: Bool) { change { $0.isForeground = isForeground } }

    func set(isPlaying: Bool) {
        guard condition.withLock({ desk.isPlaying != isPlaying }) else { return }
        change(interrupts: false) { $0.isPlaying = isPlaying }
    }

    /// 跳到别处了
    func moved() { change { _ in } }

    private func change(interrupts: Bool = true, _ edit: (inout Desk) -> Void) {
        condition.withLock {
            edit(&desk)
            if interrupts { desk.turn += 1 }
            seen = false
            condition.signal()
        }
    }

    // MARK: 线程

    /// 有新变化还没看过
    private var seen = true
    private var nap = 0.0
    private var idleSince = ContinuousClock.now

    /// 返回空就退出线程，返回假表示白醒一次
    private func waitForWork() -> Bool? {
        condition.lock()
        defer { condition.unlock() }
        if seen {
            if nap > 0 {
                condition.wait(until: Date(timeIntervalSinceNow: nap))
            } else if separator != nil {
                // 没事可做，等到该放掉模型的时候
                condition.wait(until: Date(timeIntervalSinceNow: max(0.1, Self.idleLimit - idleSince.duration(to: .now) / .seconds(1))))
            } else {
                condition.wait()
            }
            if seen, idleSince.duration(to: .now) >= .seconds(Self.idleLimit) { separator = nil }
            if seen, nap <= 0 { return desk.isClosed ? nil : false }
        }
        seen = true
        return desk.isClosed ? nil : true
    }

    private func isStale(_ turn: Int) -> Bool { condition.withLock { desk.turn != turn } }

    private func rest(_ seconds: Double) { nap = seconds }

    private func step() {
        let desk = condition.withLock { self.desk }
        let tokens = Set(desk.songs.map(\.token))
        sessions = sessions.filter { tokens.contains($0.key) }
        // 换了模型，或者改了留不留结果，都要重新来
        let recipe = desk.model.map { "\($0.files.revision)|\(desk.keeps)" }
        if recipe != self.recipe { (sessions, self.recipe) = ([:], recipe) }
        guard desk.isOn, let model = desk.model, let current = desk.songs.first else {
            report(Report(speed: speed))
            // 算好的先留着，再打开时接着用。每次都另开一份的话，这首歌放完以前旧的都占着地方
            sessions.values.forEach { ($0.decoder, $0.blocker) = (nil, nil) }
            isFilling = true
            if !desk.isOn { (loadFailed, failures) = (false, 0) }
            return rest(0)
        }
        let session = sessions[current.token] ?? Session(current)
        sessions[current.token] = session
        defer { publish(session, desk) }
        if session.blocker != nil { return rest(0) }
        guard !loadFailed else { return rest(0) }
        if isWaitingOut(current, turn: desk.turn) { return rest(3) }
        do {
            let actual = current.feed.sampleRate
            if actual > 0, actual != session.rate { (session.rate, session.store, session.decoder) = (actual, nil, nil) }
            try open(session, desk)
            guard let store = session.store else { return rest(desk.isPlaying ? 0.2 : 2) }
            try align(session, turn: desk.turn)
            // 后面可能要等很久的下载。对不齐了，或者已经跳走不算数了，都先告诉界面
            if current.feed.hasGivenUp || reported.phase == .blocked(.mismatch) { publish(session, desk) }
            let now = current.feed.positionMs
            guard let pace = pace(model) else { return rest(3) }
            let canCompute = model.files.chip == .neural || desk.isForeground
            // 只能靠显卡的设备锁屏后算不了，趁现在把整首备好
            let isLong = store.layout.count > Self.longCount
            let limit = min(pace.limit, model.files.chip == .neural ? Self.lookahead : isLong ? Self.longLookahead : .infinity)
            if isLong { forget(store, before: now) }
            if canCompute, let index = missing(store, from: now, limit: isFilling ? limit : limit / 2) {
                isFilling = true
                if let left = restLeft(pace, store, current.feed) { return rest(left) }
                try compute(index, session, model, turn: desk.turn)
                outage.count = 0
                return rest(0.001)
            }
            isFilling = false
            // 最热时只备马上要放的，下一首等这首快放完再动手
            let isNextNear = current.seconds - Double(now) / 1000 < pace.limit
            if canCompute, isNextNear, desk.songs.count > 1, !isWaitingOut(desk.songs[1], turn: desk.turn) {
                if let left = restLeft(pace, store, current.feed) { return rest(left) }
                if try prepareNext(desk.songs[1], desk, model) { return rest(0.001) }
            }
            let settled = !current.feed.needsProbe
            // 停着的时候不用反复看，开始放时会被叫醒。太热时没有备全，要等着降温
            rest(!desk.isPlaying ? (pace.isStrict ? 3 : 0) : settled ? 2 : 0.25)
        } catch SongDecoder.Trouble.interrupted {
            rest(0.1)
        } catch SongDecoder.Trouble.unreachable {
            // 地址要是过期了，再要多少遍也没有，越要越慢。播放器那边一通，马上接着算
            outage = (min(outage.count + 1, 4), desk.turn, .now + .seconds(3 << outage.count))
            rest(3)
        } catch {
            fail(session, error)
        }
    }

    /// 量过实际速度就按实际的算，热了以后芯片会变慢
    private func pace(_ model: Model) -> Pace? {
        Pace.at(ProcessInfo.processInfo.thermalState, cost: speed > 0 ? 1 / speed : model.files.cost)
    }

    /// 还要歇多久才能算下一段，不用歇返回空。拖响度、暂停都会叫醒线程，不能因此少歇
    private func restLeft(_ pace: Pace, _ store: VocalStore, _ feed: VocalFeed) -> Double? {
        let idle = worked.until.duration(to: .now) / .seconds(1)
        let left = pace.rest(after: worked.seconds, idle: idle, ahead: ahead(in: store, from: feed.positionMs))
        guard left > 0 else { return nil }
        // 等着核对位置时不能一觉睡过去
        return feed.needsProbe ? min(left, 0.25) : left
    }

    /// 从这里往后连着备好了多少秒
    private func ahead(in store: VocalStore, from ms: Int64) -> Double {
        let layout = store.layout, first = layout.index(ms: ms)
        let end = (first..<layout.count).first { !store.isDone($0) } ?? layout.count
        guard end > first else { return 0 }
        let endMs = end == layout.count ? layout.startMs(end - 1) + Int64(layout.window * 1000 / layout.rate) : layout.startMs(end)
        return max(0, Double(endMs - ms) / 1000)
    }

    private func isWaitingOut(_ song: Song, turn: Int) -> Bool {
        guard outage.count > 0, outage.turn == turn, .now < outage.until, case .stream(let loader) = song.source else { return false }
        return loader.isOutOfReach
    }

    private func fail(_ session: Session, _ error: any Error) {
        Self.log.error("separation failed: \(errorTrail(error), privacy: .public)")
        switch error {
        case SongDecoder.Trouble.unsupported: session.blocker = .format
        case is POSIXError, is CocoaError: session.blocker = .storage
        default:
            // 重新载入一遍再试，几次都不行才算这个模型用不了
            separator = nil
            failures += 1
            if failures < 3 { return rest(1) }
            loadFailed = true
        }
        rest(0)
    }

    // MARK: 每一步

    private func open(_ session: Session, _ desk: Desk) throws {
        guard session.store == nil else { return }
        let song = session.song
        guard let name = song.source.identity() else { return }
        guard let layout = VocalStore.Layout(rate: session.rate, seconds: song.seconds) else {
            // 有的格式文件里写的采样率只有实际的一半，等真放起来才知道
            if song.feed.sampleRate == 0 { return }
            throw SongDecoder.Trouble.unsupported
        }
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let url = VocalStore.file(for: "\(name)|\(desk.model?.files.revision ?? "")", in: folder)
        let busy = Set(sessions.values.compactMap { $0.store?.url.lastPathComponent } + [url.lastPathComponent])
        VocalStore.trim(folder, to: VocalStore.budget(for: folder), keeping: busy)
        let store = try VocalStore(url: url, layout: layout, keeps: desk.keeps)
        session.store = store
        song.feed.attach(store)
        Self.log.info("song \(song.token): \(layout.count) parts at \(layout.rate)")
    }

    private func missing(_ store: VocalStore, from ms: Int64, limit: Double) -> Int? {
        let layout = store.layout, end = Double(ms) + limit * 1000
        return (layout.index(ms: ms)..<layout.count).first { !store.isDone($0) && Double(layout.startMs($0)) < end }
    }

    private func forget(_ store: VocalStore, before ms: Int64) {
        let index = store.layout.index(ms: ms)
        for old in 0..<max(0, index - 40) { store.drop(old) }
    }

    private func decoder(_ session: Session, turn: Int) throws -> SongDecoder {
        if let known = session.decoder { return known }
        let made = try SongDecoder(session.song.source, rate: session.rate) { [weak self] in
            guard let self, self.waits else { return true }
            return self.isStale(self.patience ?? turn) || self.checking.map { $0.feed.turn != $0.turn } == true
        }
        session.decoder = made
        return made
    }

    /// 解码器打开一次用很久，等下载时要看的是现在这一轮
    private var patience: Int?
    /// 正在核对的是第几次换地方以后的。又换了的话，不用再等原来那里下载
    private var checking: (feed: VocalFeed, turn: Int)?
    /// 给下一首开头时不等下载，否则正在放的这首会断供
    private var waits = true

    private func compute(_ index: Int, _ session: Session, _ model: Model, turn: Int) throws {
        guard let store = session.store else { return }
        patience = turn
        let layout = store.layout, decoder = try decoder(session, turn: turn)
        let reach = Int(neri_vocal_reach(Int32(layout.ratio))), start = Int64(index * layout.hop)
        resize(&music, layout.window * 2)
        resize(&vocals, layout.window * 2)
        var valid = 0
        if layout.ratio == 1 {
            valid = try music.withUnsafeMutableBufferPointer { try decoder.read(from: start, count: layout.window, into: $0.baseAddress!) }
        } else {
            let count = layout.window * layout.ratio + 2 * reach
            resize(&raw, count * 2)
            let got = try raw.withUnsafeMutableBufferPointer { try decoder.read(from: start * Int64(layout.ratio) - Int64(reach), count: count, into: $0.baseAddress!) }
            valid = min(layout.window, max(0, got - reach) / layout.ratio)
            neri_vocal_decimate(Int32(layout.ratio), raw, &music, Int32(layout.window))
        }
        guard valid > 0 else {
            // 实际比标的时长短，后面没有声音了
            return try store.write(index, [Int16](repeating: 0, count: layout.window * 2))
        }
        let began = ContinuousClock.now
        let separator = try separator ?? load(model)
        self.separator = separator
        let ready = ContinuousClock.now
        try separator.separate(music, valid: valid, rate: layout.rate, into: &vocals)
        let samples = [Int16](unsafeUninitializedCapacity: layout.window * 2) { target, count in
            var low: Float = -1, high: Float = 1, scale: Float = 32_767
            let size = vDSP_Length(target.count)
            vocals.withUnsafeMutableBufferPointer { buffer in
                let pointer = buffer.baseAddress!
                vDSP_vclip(pointer, 1, &low, &high, pointer, 1, size)
                vDSP_vsmul(pointer, 1, &scale, pointer, 1, size)
                vDSP_vfixr16(pointer, 1, target.baseAddress!, 1, size)
            }
            count = target.count
        }
        try store.write(index, samples)
        session.computed += 1
        failures = 0
        worked = (ready.duration(to: .now) / .seconds(1), .now)
        let rate = Double(layout.window) / Double(layout.rate) / worked.seconds
        speed = speed == 0 ? rate : speed * 0.7 + rate * 0.3
        idleSince = .now
        if session.computed == 1 { Self.log.notice("first part: load \(began.duration(to: ready).description, privacy: .public), \(Int(rate))x") }
    }

    private func resize(_ buffer: inout [Float], _ count: Int) {
        if buffer.count != count { buffer = [Float](repeating: 0, count: count) }
    }

    private func load(_ model: Model) throws -> VocalSeparator { try VocalSeparator(model: model.url, files: model.files) }

    /// 下一首先算开头两段，接上时就不用等。真的算了一段返回真
    private func prepareNext(_ song: Song, _ desk: Desk, _ model: Model) throws -> Bool {
        let session = sessions[song.token] ?? Session(song)
        sessions[song.token] = session
        guard session.blocker == nil else { return false }
        waits = false
        defer { waits = true }
        do {
            try open(session, desk)
            guard let store = session.store, let index = missing(store, from: song.feed.positionMs, limit: 8) else { return false }
            // 还没下载到的先不等，别耽误正在放的
            if case .stream(let loader) = song.source, loader.read(at: 0, count: 256 << 10, asks: false) == nil { return false }
            try compute(index, session, model, turn: desk.turn)
            return true
        } catch SongDecoder.Trouble.interrupted, SongDecoder.Trouble.unreachable {
            return false
        } catch SongDecoder.Trouble.unsupported {
            session.blocker = .format
            return false
        }
    }

    // MARK: 核对位置

    /// 分离用的文件和播放器各自解码。大多数格式一个采样都不差，个别会错开一点，人声就减不干净。
    /// 拿播放器放出来的一小段和自己解出来的比一比，算出差多少
    private func align(_ session: Session, turn: Int) throws {
        guard let probe = session.song.feed.takeProbe() else { return }
        patience = turn
        checking = (session.song.feed, probe.turn)
        defer { checking = nil }
        // 整首都用存下的结果时还没打开过解码器，照样要比
        let decoder = try decoder(session, turn: turn), feed = session.song.feed
        guard Self.isLoud(probe.samples) else { return feed.settle(.quiet, turn: probe.turn) }
        // 先在附近找。长短不一的 MP3 跳转以后能差出大半秒，附近没有再找远一点
        for reach in [2205, 2 * session.rate] {
            let count = VocalFeed.probeFrames + 2 * reach
            var stereo = [Float](repeating: 0, count: count * 2)
            _ = try stereo.withUnsafeMutableBufferPointer { try decoder.read(from: probe.frame - Int64(reach), count: count, into: $0.baseAddress!) }
            guard let place = Self.offset(of: probe.samples, in: (0..<count).map { stereo[2 * $0] }) else { continue }
            if place != reach { Self.log.notice("player and decoder differ by \(place - reach) frames") }
            return feed.settle(.shift(Int64(place - reach)), turn: probe.turn)
        }
        Self.log.error("player and decoder do not match at frame \(probe.frame)")
        feed.settle(.lost, turn: probe.turn)
    }

    private static func isLoud(_ samples: [Float]) -> Bool {
        var energy: Float = 0
        vDSP_svesq(samples, 1, &energy, vDSP_Length(samples.count))
        return energy > 1e-6 * Float(samples.count)
    }

    /// `part` 和 `whole` 里从哪里开始的一段一样。太安静或者对不上返回空
    static func offset(of part: [Float], in whole: [Float]) -> Int? {
        let size = vDSP_Length(part.count), lags = whole.count - part.count + 1
        var energy: Float = 0
        vDSP_svesq(part, 1, &energy, size)
        guard lags > 0, isLoud(part) else { return nil }
        var products = [Float](repeating: 0, count: lags)
        vDSP_conv(whole, 1, part, 1, &products, 1, vDSP_Length(lags), size)
        var running: Float = 0
        vDSP_svesq(whole, 1, &running, size)
        var best = (score: -Float.infinity, index: 0)
        let center = (lags - 1) / 2
        var middle: Float = 0
        for lag in 0..<lags {
            if lag > 0 { running += whole[lag + part.count - 1] * whole[lag + part.count - 1] - whole[lag - 1] * whole[lag - 1] }
            let score = products[lag] / max(1e-9, (max(0, running) * energy).squareRoot())
            if lag == center { middle = score }
            if score > best.score { best = (score, lag) }
        }
        guard best.score > 0.9 else { return nil }
        // 音高稳定的地方错开一个周期也很像，差不多好时相信没有错开
        return middle > best.score * 0.9999 ? center : best.index
    }

    // MARK: 报告

    private func publish(_ session: Session, _ desk: Desk) {
        var next = Report(phase: .preparing, speed: speed, ahead: 0, reused: false)
        let feed = session.song.feed, now = feed.positionMs
        if let blocker = session.blocker { next.phase = .blocked(blocker) }
        else if loadFailed { next.phase = .blocked(.load) }
        else if let store = session.store {
            next.ahead = ahead(in: store, from: now)
            next.reused = session.computed == 0 && store.isDone(store.layout.index(ms: now))
            if feed.covers(now, seconds: 0.3) { next.phase = .active }
            else if feed.hasGivenUp { next.phase = .blocked(.mismatch) }
            else if let model = desk.model, pace(model) == nil { next.phase = .blocked(.hot) }
            else if session.computed > 0, !feed.isLostNow { next.phase = .catchingUp }
        }
        report(next)
    }

    private func report(_ next: Report) {
        guard next != reported else { return }
        reported = next
        onReport(next)
    }
}
