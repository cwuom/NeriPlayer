import AVFoundation
import NeriCore
import SwiftUI
import Synchronization
import Testing
@testable import NeriPlayer

struct RecognitionTests {
    /// 按钮长成封面：起点是圆的，终点是封面的圆角；弹过头时继续变大，圆角不再变
    @Test func theButtonGrowsIntoTheCover() {
        let size = StageSize(listening: 300)
        #expect(size.side(0) == size.button && size.side(1) == size.cover && size.side(1.05) > size.cover)
        #expect(size.corner(0) == size.button / 2 && size.corner(1) == StageSize.corner && size.corner(1.05) == StageSize.corner)
        #expect(size.corner(-0.02) == size.side(-0.02) / 2)
        // 认出来之后这一块要变矮，下面的歌名才升得上来，但不能盖住封面
        #expect(size.height(0) == 300 && size.height(1) > size.cover && size.height(1) < 300)
    }

    /// 麦克风给的是双声道 48 kHz：两个声道混在一起，一块接一块没有断口
    @Test func stereoBecomesOneSmoothChannel() throws {
        let format = try #require(AVAudioFormat(standardFormatWithSampleRate: 48_000, channels: 2))
        let ears = try #require(MonoConverter(from: format))
        var heard: [Float] = []
        for part in 0..<20 {
            let buffer = try #require(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 4_800))
            buffer.frameLength = 4_800
            for frame in 0..<4_800 {
                let tone = 0.5 * sin(2 * Float.pi * 440 * Float(part * 4_800 + frame) / 48_000)
                // 左边没有声音，只取第一个声道的话什么都听不到
                buffer.floatChannelData?[0][frame] = 0
                buffer.floatChannelData?[1][frame] = tone
            }
            heard += try #require(ears.convert(buffer))
        }
        #expect(abs(heard.count - 32_000) < 400)
        let steady = heard[1_600..<30_000]
        let loudest = try #require(steady.map(abs).max())
        #expect(loudest > 0.2 && loudest < 0.55, "\(loudest)")
        // 440 Hz 的声音一步最多走这么远，超过就是接缝处跳了一下
        let largestStep = zip(steady, steady.dropFirst()).map { abs($0 - $1) }.max() ?? 1
        #expect(largestStep < loudest * 2 * .pi * 440 / 16_000 * 1.1, "\(largestStep)")
    }

    /// 文件只读开头要的那么长；对方说够了就停
    @Test func filesAreReadOnlyAsFarAsNeeded() async throws {
        let scratch = Scratch(), url = scratch.folder.appending(path: "tone.wav")
        try write(seconds: 4, to: url)
        let all = Heard(), part = Heard(), enough = Heard(limit: 8_000)
        try await FileHearing.read(url, seconds: 60) { all.take($0) }
        try await FileHearing.read(url, seconds: 1.5) { part.take($0) }
        try await FileHearing.read(url, seconds: 60) { enough.take($0) }
        #expect(abs(all.count - 64_000) < 800 && abs(part.count - 24_000) < 800)
        #expect(enough.count >= 8_000 && enough.count < 40_000)
        #expect(all.loudest > 0.3)
        let words = scratch.folder.appending(path: "words.mp3")
        try Data("不是声音".utf8).write(to: words)
        await #expect(throws: (any Error).self) { try await FileHearing.read(words, seconds: 60) { _ in true } }
    }

    /// 挑来的是系统拷进来的一份，读不了也要删掉，还要说没听成
    @MainActor @Test func thePickedCopyIsGoneAfterReading() async throws {
        let scratch = Scratch(), core = core(in: scratch.folder), words = scratch.folder.appending(path: "不是 声音.mp3")
        try Data("不是声音".utf8).write(to: words)
        core.recognition.attach(device: SongEar(begin: { nil }, end: {}) { _, _ in QuietRecording() })
        core.recognition.readFile(path: words.path)
        for _ in 0..<500 where core.recognition.current.trouble == nil || FileManager.default.fileExists(atPath: words.path) { try await Task.sleep(for: .milliseconds(10)) }
        #expect(!FileManager.default.fileExists(atPath: words.path))
        #expect(core.recognition.current.trouble != nil)
    }

    /// 一圈九十根都在，一样亮的归到一起画
    @MainActor @Test func everyBarIsDrawnOnce() {
        let frame = SoundprintClock().frame(at: .now, of: AppModel.sharedCore.recognition.ring, settles: true)
        #expect(frame.levels.flatMap { $0.bars.map(\.bar) }.sorted() == Array(0..<Int(HearingRing.companion.BARS)))
        #expect(frame.levels.count <= 21 && frame.pulse < 0.01)
    }

    /// 居中的说明行数不变，但每行差不多长
    @MainActor @Test func wrappedWordsAreBalanced() {
        let words = Text(verbatim: "没认出来。靠近声源，或者等到副歌再试一次吧。").font(.headline)
        let plain = size(words, 300), balanced = size(BalancedText { words }, 300)
        #expect(balanced.height == plain.height && balanced.width < plain.width * 0.8, "\(plain) \(balanced)")
        #expect(size(BalancedText { words }, 2_000) == size(words, 2_000))
    }

    /// 正好两行的歌名要整个看得到；三行才放得下的用足宽度，不能为了匀称再多省略一截
    @MainActor @Test(arguments: [("没有尽头的夏天与海边的风还有你留下的歌", false), ("没有尽头的夏天与海边的风还有你留下的歌以及后来所有没有说出口的话都写在这里了", true)])
    func aLongTitleKeepsItsTwoLines(title: String, isCut: Bool) {
        let whole = Text(verbatim: title).font(.title2.bold())
        let shown = size(HeardTitle(title: title), 319), full = size(whole, 319)
        #expect(shown.height == size(whole.lineLimit(2), 319).height && (full.height > shown.height) == isCut)
        // 按显示出来的宽度排，行数不能变多
        #expect(size(whole, shown.width).height == full.height, "\(shown) \(full)")
    }

    /// 字调到最大，三个按钮也不能伸到屏幕外面
    @MainActor @Test(arguments: [320.0, 375, 440])
    func theActionsFitAtEveryTextSize(width: CGFloat) {
        let heard = SongGuess(song: Self.song, certainty: .high)
        for type in DynamicTypeSize.allCases {
            let actions = HeroActions(heard: heard).environment(AppModel.shared).environment(Router.shared).environment(\.dynamicTypeSize, type)
            #expect(size(actions, width).width <= width, "\(type)")
        }
    }

    /// 等着记歌名的时候按了暂停、点了别的歌、切了歌、清空了队列或者拔了耳机，就不能再放听出来的这一首
    @MainActor @Test func aLaterChoiceWins() async throws {
        let scratch = Scratch(), core = core(in: scratch.folder), player = PlayerModel(controller: core.player)
        #expect(await !player.playNow { player.choose(); return Self.song })
        #expect(await !player.playNow { core.player.pause(); return Self.song })
        // 这时本来就没在放
        #expect(await !player.playNow { core.player.onOutputDisconnected(); return Self.song })
        #expect(core.player.current.song == nil)
        // 队列页和锁屏直接找核心，不经过这里
        core.player.append(songs: ["2", "3", "4"].map(Self.song(numbered:)))
        for (index, change) in [{ core.player.next() }, { core.player.jumpTo(index: 0) }, { core.player.clearUpcoming() }].enumerated() {
            #expect(await !player.playNow { change(); return Self.song }, "\(index)")
        }
        #expect(core.player.current.song?.id == "2" && core.player.current.queue.songs.count == 1)
        #expect(await !player.play { core.player.clear(); return [Self.song] })
        #expect(core.player.current.song == nil)
        #expect(await player.playNow { Self.song })
        #expect(core.player.current.song?.key == Self.song.key)
        core.player.clear()
    }

    /// 录完音换回放歌的设置要一会儿，这时改了“允许与其他应用同时播放”，以新的为准
    @MainActor @Test func aSettingChangedWhileTheMicrophoneClosesIsKept() async throws {
        let scratch = Scratch(), core = core(in: scratch.folder), session = AVAudioSession.sharedInstance()
        let bridge = PlaybackBridge(cache: StreamCache(directory: scratch.folder, limitBytes: 1_000_000), controller: core.player)
        var settings = SoundSettings()
        for mixes in [true, false] {
            _ = await bridge.beginRecording()
            #expect(session.category == .playAndRecord)
            let closing = Task { await bridge.endRecording() }
            await Task.yield()
            settings.mixesWithOthers = mixes
            bridge.apply(SoundTarget.Values(), settings)
            await closing.value
            #expect(session.category == .playback && session.categoryOptions.contains(.mixWithOthers) == mixes)
        }
    }

    /// 只记下有没有真的打开过
    nonisolated private final class QuietRecording: Recording {
        let starts = Mutex(0)
        func start() async { starts.withLock { $0 += 1 } }
        func abandon() {}
        func stop() async {}
    }

    /// 系统换声音设置要一会儿，这时用户已经停了，麦克风就不能再打开
    @MainActor @Test func stoppingWhileTheSystemIsSlowNeverOpensTheMicrophone() async throws {
        let scratch = Scratch(), core = core(in: scratch.folder), recording = QuietRecording()
        var isBeginning = false, ends = 0, gate: CheckedContinuation<Void, Never>?
        let ear = SongEar(begin: {
            isBeginning = true
            await withCheckedContinuation { gate = $0 }
            return nil
        }, end: { ends += 1 }) { _, _ in recording }
        core.recognition.attach(device: ear)
        core.recognition.listen()
        for _ in 0..<200 where !isBeginning { try await Task.sleep(for: .milliseconds(10)) }
        core.recognition.stop()
        try await Task.sleep(for: .milliseconds(100))
        try #require(gate).resume()
        for _ in 0..<200 where ends == 0 { try await Task.sleep(for: .milliseconds(10)) }
        #expect(recording.starts.withLock { $0 } == 0 && ends == 1)
        // 再点一次照样能听
        gate = nil
        core.recognition.listen()
        for _ in 0..<200 where gate == nil { try await Task.sleep(for: .milliseconds(10)) }
        try #require(gate).resume()
        for _ in 0..<200 where recording.starts.withLock({ $0 }) == 0 { try await Task.sleep(for: .milliseconds(10)) }
        #expect(recording.starts.withLock { $0 } == 1)
        core.recognition.stop()
        for _ in 0..<200 where ends == 1 { try await Task.sleep(for: .milliseconds(10)) }
    }

    private func core(in folder: URL) -> MusicCore {
        MusicCore(
            config: CoreConfig(
                databasePath: folder.appending(path: "library.db").path, documentsPath: folder.path, downloadsPath: folder.path,
                syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)
            ),
            vault: KeychainVault()
        )
    }

    private static let song = song(numbered: "1")

    private static func song(numbered id: String) -> Song {
        Song(
            platform: .local, id: id, title: "晴空", artist: "林夏", album: "", durationMs: 1_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
    }

    @MainActor private func size(_ view: some View, _ width: CGFloat) -> CGSize { UIHostingController(rootView: view).sizeThatFits(in: CGSize(width: width, height: 1_000)) }

    private func write(seconds: Int, to url: URL) throws {
        let format = try #require(AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 2))
        let file = try AVAudioFile(forWriting: url, settings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 16, AVLinearPCMIsFloatKey: false
        ])
        let frames = seconds * 44_100
        let buffer = try #require(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(frames)))
        buffer.frameLength = AVAudioFrameCount(frames)
        for frame in 0..<frames { for channel in 0..<2 { buffer.floatChannelData?[channel][frame] = 0.5 * sin(Float(frame) * 0.06) } }
        try file.write(from: buffer)
    }

    private nonisolated final class Heard: @unchecked Sendable {
        private(set) var count = 0
        private(set) var loudest: Float = 0
        private let limit: Int

        init(limit: Int = .max) { self.limit = limit }

        func take(_ samples: [Float]) -> Bool {
            count += samples.count
            loudest = max(loudest, samples.map(abs).max() ?? 0)
            return count < limit
        }
    }
}
