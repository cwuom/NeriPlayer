import AVFoundation
import NeriCore
import Synchronization

/// 听歌识曲的耳朵：录周围的声音，也读用户挑的文件。
/// 核心只在主线程上叫它，声音从后台线程一块块交回去
final class SongEar: RecognitionDevice {
    /// 用户从“文件”里挑的那一个，读它要先向系统要权限
    var picked: URL?

    /// 声音设置换成能录音的，返回空表示换好了
    private let begin: () async -> String?
    private let end: () async -> Void
    private let record: (RecognitionSink, @escaping @Sendable () -> Void) -> any Recording
    private var recording: (any Recording)?
    /// 第几次录音。声音够了的消息晚到时，不能把后来那一次关掉
    private var number = 0
    private var turn: Task<Void, Never>?
    /// 要求过几次关掉。排着队的打开看到变了，就不用再开
    private var closings = 0

    convenience init(bridge: PlaybackBridge) {
        self.init(begin: bridge.beginRecording, end: bridge.endRecording) { MicrophoneRecording(sink: $0, onEnough: $1) }
    }

    init(begin: @escaping () async -> String?, end: @escaping () async -> Void, record: @escaping (RecognitionSink, @escaping @Sendable () -> Void) -> any Recording) {
        (self.begin, self.end, self.record) = (begin, end, record)
    }

    func openMicrophone(sink: RecognitionSink) {
        let closings = closings
        next { ear in
            guard ear.closings == closings else { return }
            if let refusal = await ear.begin() { return sink.fail(reason: refusal) }
            // 换设置要一会儿，这时用户可能已经停了。设置由排在后面的关闭换回去
            guard ear.closings == closings else { return }
            ear.number += 1
            let number = ear.number
            let recording = ear.record(sink) { [weak ear] in Task { @MainActor in ear?.hasEnough(number) } }
            ear.recording = recording
            await recording.start()
        }
    }

    func closeMicrophone(onClosed: @escaping () -> Void) {
        closings += 1
        recording?.abandon()
        next { ear in
            await ear.close()
            onClosed()
        }
    }

    private func hasEnough(_ number: Int) {
        next { ear in if ear.number == number { await ear.close() } }
    }

    private func close() async {
        await recording?.stop()
        recording = nil
        await end()
    }

    /// 开和关都要等系统，一件做完再做下一件
    private func next(_ work: @escaping (SongEar) async -> Void) {
        let before = turn
        turn = Task {
            await before?.value
            await work(self)
        }
    }

    func readFile(path: String, seconds: Int32, sink: RecognitionSink) {
        let url = picked ?? URL(filePath: path)
        Task.detached(priority: .userInitiated) {
            let hasAccess = url.startAccessingSecurityScopedResource()
            defer { if hasAccess { url.stopAccessingSecurityScopedResource() } }
            do {
                try await FileHearing.read(FileHearing.arrive(url), seconds: Double(seconds)) { samples in
                    var samples = samples
                    return samples.withUnsafeMutableBufferPointer { sink.hear(samples: $0.baseAddress!, count: Int32($0.count)) }
                }
                sink.finish()
            } catch { sink.fail(reason: errorTrail(error)) }
        }
    }
}

/// 读音频文件，也读视频里的声音。一块块交给 `take`，它说够了就停
nonisolated enum FileHearing {
    /// iCloud 里还没下载到手机上的文件，这样要一次会先下载
    static func arrive(_ url: URL) throws -> URL {
        var refusal: NSError?, arrived: URL?
        NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: &refusal) { arrived = $0 }
        if let refusal { throw refusal }
        return arrived ?? url
    }

    @concurrent
    static func read(_ url: URL, seconds: Double, into take: @Sendable ([Float]) -> Bool) async throws {
        let asset = AVURLAsset(url: url)
        guard let track = try await asset.loadTracks(withMediaType: .audio).first else { throw CocoaError(.fileReadCorruptFile) }
        let reader = try AVAssetReader(asset: asset)
        let output = AVAssetReaderTrackOutput(track: track, outputSettings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: Double(RecognitionSink.companion.SAMPLE_RATE), AVNumberOfChannelsKey: 1,
            AVLinearPCMBitDepthKey: 32, AVLinearPCMIsFloatKey: true, AVLinearPCMIsNonInterleaved: false, AVLinearPCMIsBigEndianKey: false
        ])
        reader.timeRange = CMTimeRange(start: .zero, duration: CMTime(seconds: seconds, preferredTimescale: 600))
        reader.add(output)
        guard reader.startReading() else { throw reader.error ?? CocoaError(.fileReadCorruptFile) }
        while let block = output.copyNextSampleBuffer() {
            var samples = [Float](repeating: 0, count: (block.dataBuffer?.dataLength ?? 0) / MemoryLayout<Float>.size)
            guard !samples.isEmpty else { continue }
            try samples.withUnsafeMutableBytes { try block.dataBuffer?.copyDataBytes(to: $0) }
            guard take(samples) else { return reader.cancelReading() }
        }
        if let error = reader.error { throw error }
    }
}

nonisolated protocol Recording: Sendable {
    func start() async
    /// 不用等前面的做完，还没打开的不再打开
    func abandon()
    func stop() async
}

/// 一次录音。引擎的开关和声音的搬运都在自己的队列里，不占主线程
private nonisolated final class MicrophoneRecording: Recording, @unchecked Sendable {
    /// 系统一次给出十分之一秒左右，拆成小块均匀地交出去，画面上的声纹才是连续长出来的
    private static let piece = Int(RecognitionSink.companion.SAMPLE_RATE) / 40
    /// 换设备时要重接几次才稳定下来，但不能没完没了
    private static let mostRestarts = 8

    private let queue = DispatchQueue(label: "moe.ouom.neriplayer.recognition", qos: .userInitiated)
    private let engine = AVAudioEngine()
    private let sink: RecognitionSink
    private let onEnough: @Sendable () -> Void
    private var waiting: [Float] = []
    private var observers: [any NSObjectProtocol] = []
    private var restarts = 0
    private var isOver = false
    private let isAbandoned = Atomic(false)

    init(sink: RecognitionSink, onEnough: @escaping @Sendable () -> Void) { (self.sink, self.onEnough) = (sink, onEnough) }

    func start() async {
        await onQueue { ear in
            ear.observe()
            ear.connect()
        }
    }

    func abandon() { isAbandoned.store(true, ordering: .relaxed) }

    func stop() async { await onQueue { $0.shut() } }

    private func onQueue(_ work: @escaping @Sendable (MicrophoneRecording) -> Void) async {
        await withCheckedContinuation { done in
            queue.async {
                work(self)
                done.resume()
            }
        }
    }

    private func connect() {
        guard !isOver, !isAbandoned.load(ordering: .relaxed) else { return }
        let input = engine.inputNode, format = input.outputFormat(forBus: 0)
        input.removeTap(onBus: 0)
        guard format.sampleRate > 0, format.channelCount > 0, let ears = MonoConverter(from: format) else { return fail("no microphone") }
        input.installTap(onBus: 0, bufferSize: 1024, format: format) { [weak self] buffer, _ in
            guard let self, let samples = ears.convert(buffer) else { return }
            queue.async { self.take(samples) }
        }
        engine.prepare()
        guard !isAbandoned.load(ordering: .relaxed) else { return }
        do { try engine.start() } catch { fail(errorTrail(error)) }
    }

    private func take(_ samples: [Float]) {
        guard !isOver else { return }
        let before = waiting.count / Self.piece
        waiting += samples
        for step in 0..<(waiting.count / Self.piece - before) {
            queue.asyncAfter(deadline: .now() + Double(step) / 40) { [weak self] in self?.hand() }
        }
    }

    private func hand() {
        guard !isOver, waiting.count >= Self.piece else { return }
        let isWanted = waiting.withUnsafeMutableBufferPointer { sink.hear(samples: $0.baseAddress!, count: Int32(Self.piece)) }
        waiting.removeFirst(Self.piece)
        guard !isWanted else { return }
        // 已经够了，不用等答复回来，马上放开麦克风
        shut()
        onEnough()
    }

    private func observe() {
        func watch(_ name: Notification.Name, _ object: Any?, _ react: @escaping @Sendable (MicrophoneRecording, Notification) -> Void) {
            observers.append(NotificationCenter.default.addObserver(forName: name, object: object, queue: nil) { [weak self] note in
                guard let self else { return }
                react(self, note)
            })
        }
        // 插拔耳机、切到别的麦克风时引擎会停下，要按新的格式重接
        watch(.AVAudioEngineConfigurationChange, engine) { ear, _ in
            ear.queue.async {
                ear.restarts += 1
                if ear.restarts > Self.mostRestarts { ear.fail("the microphone keeps changing") } else { ear.connect() }
            }
        }
        watch(AVAudioSession.interruptionNotification, nil) { ear, note in
            guard note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt == AVAudioSession.InterruptionType.began.rawValue else { return }
            ear.queue.async { ear.fail("interrupted by the system") }
        }
        watch(AVAudioSession.mediaServicesWereResetNotification, nil) { ear, _ in ear.queue.async { ear.fail("media services were reset") } }
    }

    private func fail(_ reason: String) {
        guard !isOver else { return }
        shut()
        sink.fail(reason: reason)
    }

    private func shut() {
        guard !isOver else { return }
        isOver = true
        observers.forEach(NotificationCenter.default.removeObserver)
        observers = []
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        waiting = []
    }
}

/// 把麦克风的声音变成指纹要的单声道。每次重接都新建一个，只在录音回调里用
nonisolated final class MonoConverter: @unchecked Sendable {
    private let converter: AVAudioConverter
    private let output: AVAudioFormat
    private let ratio: Double

    init?(from format: AVAudioFormat) {
        guard let output = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: Double(RecognitionSink.companion.SAMPLE_RATE), channels: 1, interleaved: false),
              let converter = AVAudioConverter(from: format, to: output) else { return nil }
        // 不写明的话只取第一个声道
        converter.downmix = true
        (self.converter, self.output, ratio) = (converter, output, output.sampleRate / format.sampleRate)
    }

    func convert(_ buffer: AVAudioPCMBuffer) -> [Float]? {
        let room = AVAudioFrameCount((Double(buffer.frameLength) * ratio).rounded(.up)) + 32
        guard buffer.frameLength > 0, let target = AVAudioPCMBuffer(pcmFormat: output, frameCapacity: room) else { return nil }
        var isGiven = false, failure: NSError?
        // 说“暂时没有了”，不说“结束了”：转换器要留着上一块的尾巴，接缝处才没有杂音
        let status = converter.convert(to: target, error: &failure) { _, state in
            defer { isGiven = true }
            state.pointee = isGiven ? .noDataNow : .haveData
            return isGiven ? nil : buffer
        }
        guard status != .error, let samples = target.floatChannelData?[0] else { return nil }
        return Array(UnsafeBufferPointer(start: samples, count: Int(target.frameLength)))
    }
}
