import AVFoundation
import NeriCore
import os

/// 给正在播放的歌补齐高潮和情绪：先问平台，再等整首都在本机之后听一遍。
///
/// 只分析真的听了几秒的歌；省电模式、机身发热时不做。整个过程不发出声音
final class InsightRunner {
    private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "insight")

    private let core: MusicCore
    private let local: LocalLibrary
    private let player: PlayerModel
    private let cache: StreamCache
    private var task: Task<Void, Never>?
    private var current: String?
    /// 还没开始放时，已经把存着的结论拿出来过的那一首
    private var shown: String?

    init(core: MusicCore, player: PlayerModel, cache: StreamCache, local: LocalLibrary) {
        self.core = core
        self.local = local
        self.player = player
        self.cache = cache
        player.trackObservers.append { [weak self] in self?.update() }
    }

    /// 开关或者优先来源变了，正在放的这首重新来
    func settingsChanged() {
        stop()
        shown = nil
        player.insight = nil
        update()
    }

    /// 把下载好的、还没有结论的歌都听一遍。全部看完返回真，中途被叫停或者太热返回假
    func analyzeDownloads() async -> Bool {
        guard let records = try? await core.downloads() else { return false }
        for record in records {
            guard !Task.isCancelled, ProcessInfo.processInfo.thermalState.rawValue < ProcessInfo.ThermalState.serious.rawValue else { return false }
            let file = DownloadManager.folder.appending(path: record.fileName)
            guard let duration = try? await AVURLAsset(url: file).load(.duration), duration.isNumeric else { continue }
            let durationMs = Int64(duration.seconds * 1000)
            guard (try? await core.insights.needsAnalysis(song: record.song, durationMs: durationMs))?.boolValue == true else { continue }
            guard let analysis = try? await Self.listen(to: file) else { continue }
            _ = try? await core.insights.finish(song: record.song, durationMs: durationMs, analysis: analysis, embeddedLyrics: nil)
        }
        return !Task.isCancelled
    }

    private func update() {
        guard let song = player.song else { return stop() }
        let durationMs = player.durationMs
        let key = "\(song.key)@\(durationMs / 1000)"
        guard key != current else { return }
        let isPlaying = player.isAdvancing && player.controller.current.stream != nil
        guard isPlaying || shown != key else { return }
        stop()
        guard durationMs > 0, !player.isPreview else { return }
        guard isPlaying, let stream = player.controller.current.stream else {
            // 刚打开应用、还没点播放时，上次的高潮标记也该在进度条上
            shown = key
            return task = Task { publish(try? await core.insights.stored(song: song, durationMs: durationMs), for: song) }
        }
        current = key
        task = Task(priority: .utility) { await run(song, durationMs: durationMs, stream: stream) }
    }

    private func stop() {
        task?.cancel()
        task = nil
        current = nil
    }

    private func run(_ song: Song, durationMs: Int64, stream: ResolvedStream) async {
        publish(try? await core.insights.stored(song: song, durationMs: durationMs), for: song)
        // 连着切歌时不白问
        try? await Task.sleep(for: .seconds(2.5))
        guard !Task.isCancelled else { return }
        publish(try? await core.insights.lookUp(song: song, durationMs: durationMs), for: song)
        guard (try? await core.insights.needsAnalysis(song: song, durationMs: durationMs))?.boolValue == true else { return }
        guard let file = await wholeFile(stream), !Task.isCancelled else { return }
        do {
            let started = ContinuousClock.now
            let analysis = try await Self.listen(to: file)
            let embedded = await local.lyrics(for: song)
            let found = try await core.insights.finish(song: song, durationMs: durationMs, analysis: analysis, embeddedLyrics: embedded)
            Self.log.info("analyzed in \(started.duration(to: .now).description, privacy: .public)")
            publish(found, for: song)
        } catch {
            if !error.isCancellation { Self.log.error("analysis failed: \(error.localizedDescription, privacy: .public)") }
        }
    }

    private func publish(_ insight: SongInsight?, for song: Song) {
        guard let insight, player.song?.key == song.key else { return }
        player.insight = insight
    }

    /// 本地和下载的歌直接有文件；在线播放的等缓存收全，收不全就算了，不为分析多花流量
    private func wholeFile(_ stream: ResolvedStream) async -> URL? {
        while !Task.isCancelled {
            let process = ProcessInfo.processInfo
            if !process.isLowPowerModeEnabled, process.thermalState.rawValue < ProcessInfo.ThermalState.serious.rawValue {
                if stream.isLocalFile { return URL(filePath: stream.url) }
                if let file = cache.completeFile(key: stream.cacheKey) { return file }
            }
            try? await Task.sleep(for: .seconds(8))
        }
        return nil
    }

    /// 一边解码一边送进分析器，内存里始终只有一小块
    @concurrent
    private nonisolated static func listen(to file: URL) async throws -> AudioAnalysis {
        let asset = AVURLAsset(url: file)
        guard let track = try await asset.loadTracks(withMediaType: .audio).first,
              let format = try await track.load(.formatDescriptions).first,
              let layout = CMAudioFormatDescriptionGetStreamBasicDescription(format)?.pointee, layout.mSampleRate >= 8000 else { throw CocoaError(.fileReadCorruptFile) }
        let channels = min(2, max(1, Int(layout.mChannelsPerFrame)))
        let reader = try AVAssetReader(asset: asset)
        let output = AVAssetReaderTrackOutput(track: track, outputSettings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVLinearPCMBitDepthKey: 32, AVLinearPCMIsFloatKey: true,
            AVLinearPCMIsNonInterleaved: false, AVLinearPCMIsBigEndianKey: false, AVNumberOfChannelsKey: channels,
            AVSampleRateKey: layout.mSampleRate
        ])
        output.alwaysCopiesSampleData = false
        reader.add(output)
        guard reader.startReading() else { throw reader.error ?? CocoaError(.fileReadUnknown) }
        let analysis = AudioAnalysis(sampleRate: Int32(layout.mSampleRate))
        while let sample = output.copyNextSampleBuffer() {
            if Task.isCancelled { reader.cancelReading(); throw CancellationError() }
            guard let block = CMSampleBufferGetDataBuffer(sample) else { continue }
            try block.withContiguousStorage { bytes in
                let samples = bytes.assumingMemoryBound(to: Float.self)
                guard let base = samples.baseAddress else { return }
                analysis.push(samples: UnsafeMutablePointer(mutating: base), channels: Int32(channels), frames: Int32(samples.count / channels))
            }
            // 让出处理器，正在播放的声音和界面优先
            await Task.yield()
        }
        guard reader.status == .completed else { throw reader.error ?? CocoaError(.fileReadCorruptFile) }
        return analysis
    }
}
