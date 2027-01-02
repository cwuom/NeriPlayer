import AVFoundation
import os
import Synchronization

/// 交给系统铺开的一首歌：从头到尾说成一份六声道的声音，系统才肯跟着头转。中途才变成六声道的，它只会折回左右两个。
///
/// 说给播放器听的前两路是原来的左右，后面两对是早到一小段的同样的声音。声音处理环节靠早到的往后多看，
/// 当场加音效、铺成真正的六路，所以改设置马上听得到。放到哪一段才解哪一段，不落盘
nonisolated final class SpatialBed: NSObject, AVAssetResourceLoaderDelegate, @unchecked Sendable {
    static let channels = Int(NeriSpatialChannels)
    /// 自己做的文件里只有一条音轨，号码是固定的
    static let trackID: CMPersistentTrackID = 1

    private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "spatial")
    private static let frameBytes = channels * MemoryLayout<Float>.size
    private static let chunk = 8_192
    /// 播放器存够了会说不要了。给得比它说得还快的话，会白算很多
    private static let pace = DispatchTimeInterval.milliseconds(2)

    private struct Song {
        let decoder: SongDecoder
        let rate: Int
        let frames: Int
        /// 两份早到的各早多少帧，后一份更早
        let leads: [Int]
        let header: Data
        var length: Int64 { Int64(header.count) + Int64(frames) * Int64(SpatialBed.frameBytes) }
    }

    private final class Job: @unchecked Sendable {
        let request: AVAssetResourceLoadingRequest
        let isCancelled = Atomic<Bool>(false)
        /// 给到哪里了，只在 `queue` 上用
        var position: Int64

        init(_ request: AVAssetResourceLoadingRequest) {
            self.request = request
            position = request.dataRequest?.requestedOffset ?? 0
        }
    }

    private let source: SongSource
    private let placement: @Sendable () -> Data?
    private let knobs: SpatialKnobs
    private let onUnfit: @Sendable () -> Void
    /// 解码，等下载时会停在这里，所以收请求另外用一条
    private let queue = DispatchQueue(label: "moe.ouom.neriplayer.bed", qos: .userInitiated)
    private let desk = DispatchQueue(label: "moe.ouom.neriplayer.bed.requests", qos: .userInitiated)
    private let isRetired = Atomic<Bool>(false)
    /// 开始给声音以前就准备好了，音频线程拿到真的声音时一定已经有
    private let core = Atomic<OpaquePointer?>(nil)
    private let known = OSAllocatedUnfairLock<AudioDetails?>(initialState: nil)

    // 只在 desk 上用
    private var jobs: [ObjectIdentifier: Job] = [:]
    private var opening: Task<Void, Never>?

    // 只在 queue 上用
    private var song: Song?
    private var waiting: [Job] = []
    private var current: Job?
    private var window = (start: Int64(0), sound: [Float]())
    private var isBroken = false
    private var hasMap = false

    /// `placement` 给出摆法，没有就原样铺开。`onUnfit` 在这首歌做不成六声道时调用，不在主线程
    init(source: SongSource, knobs: SpatialKnobs, placement: @escaping @Sendable () -> Data?, onUnfit: @escaping @Sendable () -> Void) {
        (self.source, self.knobs, self.placement, self.onUnfit) = (source, knobs, placement, onUnfit)
    }

    deinit {
        opening?.cancel()
        if let core = core.load(ordering: .acquiring) { neri_spatial_bed_destroy(core) }
    }

    func makeAsset() -> AVURLAsset {
        let asset = AVURLAsset(url: URL(string: "neribed://song/\(UUID().uuidString).caf")!, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])
        asset.resourceLoader.setDelegate(self, queue: desk)
        return asset
    }

    /// 歌本来是什么格式。播放器看到的是铺开用的，不能拿去给人看
    var details: AudioDetails? { known.withLock { $0 } }

    /// 正在放的这首刚算好摆法，接着用上，声音不断
    func place() {
        queue.async { [self] in if let song, let core = core.load(ordering: .acquiring) { adopt(in: core, seconds: Double(song.frames) / Double(song.rate)) } }
    }

    private func adopt(in core: OpaquePointer, seconds: Double) {
        guard !hasMap, let map = SpatialFacts.usable(placement(), for: seconds) else { return }
        hasMap = map.withUnsafeBytes { bytes in neri_spatial_bed_place(core, bytes.bindMemory(to: UInt8.self).baseAddress!, Int32(bytes.count)) }
    }

    /// 换掉了，不再等下载，正在打开的也不用打开了
    func retire() {
        isRetired.store(true, ordering: .relaxed)
        desk.async { [weak self] in self?.opening?.cancel() }
    }

    // MARK: 音频线程

    private var version = 0

    /// 声音开始以前叫一次。系统没照着六声道给的话，早到的那两路会混进来，只能改放普通的
    func accepts(_ format: AudioStreamBasicDescription) -> Bool {
        let isRight = Int(format.mChannelsPerFrame) == Self.channels
        if !isRight { queue.async { [weak self] in self?.refuse("the system gave \(format.mChannelsPerFrame) channels") } }
        return isRight
    }

    func play(in sound: OpaquePointer, channels: UnsafePointer<UnsafeMutablePointer<Float>>, stride: Int, frames: Int, at frame: Int64) {
        guard let core = core.load(ordering: .acquiring) else { return Self.silence(channels, count: Self.channels, stride: stride, frames: frames) }
        if let (taste, latest) = knobs.read(after: version) {
            version = latest
            neri_spatial_bed_season(core, taste)
        }
        neri_sound_surround(sound, core, frame, channels, Int32(stride), Int32(frames))
    }

    /// 后面几路是早到的声音，不铺开就不能放出来
    static func silence(_ channels: UnsafePointer<UnsafeMutablePointer<Float>>, count: Int, stride: Int, frames: Int) {
        for channel in 0..<count { for index in 0..<frames { channels[channel][index * stride] = 0 } }
    }

    // MARK: AVAssetResourceLoaderDelegate

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource request: AVAssetResourceLoadingRequest) -> Bool {
        let job = Job(request)
        jobs[ObjectIdentifier(request)] = job
        queue.async { [self] in
            waiting.append(job)
            if song != nil { serve() }
        }
        if opening == nil { opening = Task { [weak self] in await self?.open() } }
        return true
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, didCancel request: AVAssetResourceLoadingRequest) {
        jobs.removeValue(forKey: ObjectIdentifier(request))?.isCancelled.store(true, ordering: .relaxed)
    }

    // MARK: 打开

    /// 耳机最多收到 48 kHz，更高的先降下来，省一半的力气
    static func rate(for original: Double) -> Int {
        let rate = Int(original)
        return (32_000...48_000).contains(rate) ? rate : rate % 11_025 == 0 ? 44_100 : 48_000
    }

    var leadsForTesting: [Int] { queue.sync { song?.leads ?? [] } }
    /// 用上摆法了没有
    var hasMapForTesting: Bool { queue.sync { hasMap } }

    /// 播放器会收到的文件里的一段
    func dataForTesting(at offset: Int64, count: Int) async throws -> Data? {
        if queue.sync(execute: { song == nil }) { await open() }
        return try await withCheckedThrowingContinuation { done in
            queue.async { [self] in done.resume(with: Result { try song.map { try bytes(of: $0, at: offset, count: min(count, Int($0.length - offset))) } }) }
        }
    }

    private func open() async {
        do {
            let asset: AVURLAsset
            switch source {
            case .file(let url, _): asset = AVURLAsset(url: url, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])
            case .stream(let loader):
                _ = try await loader.open()
                asset = loader.makeAsset()
            }
            guard let track = try await asset.loadTracks(withMediaType: .audio).first, let format = try await track.load(.formatDescriptions).first,
                  let layout = CMAudioFormatDescriptionGetStreamBasicDescription(format)?.pointee else { throw SongDecoder.Trouble.unsupported }
            let seconds = try await asset.load(.duration).seconds
            guard seconds.isFinite, seconds > 0, (1...2).contains(layout.mChannelsPerFrame) else { throw SongDecoder.Trouble.unsupported }
            let details = if case .stream(let loader) = source { loader.details } else { nil as AudioDetails? }
            known.withLock { $0 = details ?? AudioDetails(layout) }
            queue.async { [weak self] in self?.begin(rate: Self.rate(for: layout.mSampleRate), seconds: seconds) }
        } catch is CancellationError { return } catch { queue.async { [weak self] in self?.fail(error) } }
    }

    private func begin(rate: Int, seconds: Double) {
        do {
            let decoder = try SongDecoder(source, rate: rate) { [weak self] in self?.isInterrupted ?? true }
            guard let made = neri_spatial_bed_create(Double(rate)) else { throw SongDecoder.Trouble.unsupported }
            adopt(in: made, seconds: seconds)
            let frames = Int((seconds * Double(rate)).rounded()), leads = (0..<Int(NeriSpatialBedCopies)).map { Int(neri_spatial_bed_lead(made, Int32($0))) }
            let header = CafHeader.make(rate: rate, channels: Self.channels, bits: 32, isFloat: true, layout: kAudioChannelLayoutTag_MPEG_5_1_A, bytes: frames * Self.frameBytes)
            core.store(made, ordering: .releasing)
            song = Song(decoder: decoder, rate: rate, frames: frames, leads: leads, header: header)
            serve()
        } catch { fail(error) }
    }

    /// 正在给的那一段不要了，或者整首歌都换掉了
    private var isInterrupted: Bool { isRetired.load(ordering: .relaxed) || current?.isCancelled.load(ordering: .relaxed) == true }

    /// 网络不通时和普通的歌一样报给播放器，由核心换个地址接着放；别的原因改放普通的双声道
    private func fail(_ error: any Error) {
        let isUnreachable = if case SongDecoder.Trouble.unreachable = error { true } else { false }
        guard isUnreachable || isNetworkTrouble(error) else { return refuse(errorTrail(error)) }
        guard !isBroken, !isRetired.load(ordering: .relaxed) else { return }
        isBroken = true
        let reason = isUnreachable ? URLError(.networkConnectionLost) : error
        desk.async { [self] in
            jobs.values.forEach { $0.request.finishLoading(with: reason) }
            jobs = [:]
        }
    }

    private func refuse(_ reason: String) {
        guard !isBroken, !isRetired.load(ordering: .relaxed) else { return }
        Self.log.error("back to stereo: \(reason, privacy: .public)")
        isBroken = true
        onUnfit()
    }

    // MARK: 给声音

    private func serve() {
        guard let song, !isBroken else { return }
        let ready = waiting
        waiting = []
        for job in ready where !job.isCancelled.load(ordering: .relaxed) {
            if let information = job.request.contentInformationRequest {
                information.contentType = "com.apple.coreaudio-format"
                information.contentLength = song.length
                information.isByteRangeAccessSupported = true
            }
            feed(job)
        }
    }

    /// 每次只给一小段再排队，随时能停
    private func feed(_ job: Job) {
        guard let song, !isBroken, !isRetired.load(ordering: .relaxed), !job.isCancelled.load(ordering: .relaxed) else { return }
        let request = job.request
        let end = request.dataRequest.map { $0.requestsAllDataToEndOfResource ? song.length : min(song.length, $0.requestedOffset + Int64($0.requestedLength)) } ?? 0
        guard job.position < end else {
            request.finishLoading()
            desk.async { [weak self] in self?.jobs.removeValue(forKey: ObjectIdentifier(request)) }
            return
        }
        current = job
        defer { current = nil }
        do {
            let data = try bytes(of: song, at: job.position, count: Int(min(end - job.position, Int64(Self.chunk * Self.frameBytes))))
            request.dataRequest?.respond(with: data)
            job.position += Int64(data.count)
            queue.asyncAfter(deadline: .now() + Self.pace) { [weak self] in self?.feed(job) }
        } catch SongDecoder.Trouble.interrupted {
            // 不要了的那一段，没有什么要收拾的
        } catch { fail(error) }
    }

    private func bytes(of song: Song, at offset: Int64, count: Int) throws -> Data {
        var result = offset < song.header.count ? Data(song.header.dropFirst(Int(offset)).prefix(count)) : Data()
        let from = Int(offset) + result.count - song.header.count, wanted = count - result.count
        guard wanted > 0 else { return result }
        let first = from / Self.frameBytes, last = (from + wanted - 1) / Self.frameBytes, frames = last - first + 1
        let sound = try stereo(from: Int64(first), count: frames + song.leads.last!, decoder: song.decoder)
        var bed = [Float](repeating: 0, count: frames * Self.channels)
        let chain = [0] + song.leads
        for index in 0..<frames {
            for (pair, lead) in zip(0..., chain) {
                let to = index * Self.channels + 2 * pair, from = 2 * (index + lead)
                (bed[to], bed[to + 1]) = (sound[from], sound[from + 1])
            }
        }
        let skipped = from - first * Self.frameBytes
        bed.withUnsafeBytes { result.append(contentsOf: $0[skipped..<skipped + wanted]) }
        return result
    }

    /// 连着要的，早到的那一段上次已经解过，接着往后解就行。结尾以后是静音
    private func stereo(from frame: Int64, count: Int, decoder: SongDecoder) throws -> ArraySlice<Float> {
        let end = window.start + Int64(window.sound.count / 2)
        if (window.start...end).contains(frame) { window.sound.removeFirst(Int(frame - window.start) * 2) } else { window.sound.removeAll(keepingCapacity: true) }
        window.start = frame
        let missing = count - window.sound.count / 2
        if missing > 0 {
            var fresh = [Float](repeating: 0, count: missing * 2)
            let from = frame + Int64(window.sound.count / 2)
            _ = try fresh.withUnsafeMutableBufferPointer { try decoder.read(from: from, count: missing, into: $0.baseAddress!) }
            window.sound += fresh
        }
        return window.sound[..<(count * 2)]
    }
}
