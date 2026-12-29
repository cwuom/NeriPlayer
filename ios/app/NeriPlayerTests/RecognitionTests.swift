import AVFoundation
import NeriCore
import SwiftUI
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

    /// 一圈九十根都在，一样亮的归到一起画
    @MainActor @Test func everyBarIsDrawnOnce() {
        let frame = SoundprintClock().frame(at: .now, of: AppModel.sharedCore.recognition.ring, settles: true)
        #expect(frame.levels.flatMap { $0.bars.map(\.bar) }.sorted() == Array(0..<Int(HearingRing.companion.BARS)))
        #expect(frame.levels.count <= 21 && frame.pulse < 0.01)
    }

    /// 居中的说明行数不变，但每行差不多长
    @MainActor @Test func wrappedWordsAreBalanced() {
        let words = Text(verbatim: "没认出来。靠近声源，或者等到副歌再试一次吧。").font(.headline)
        func size(_ view: some View, _ width: CGFloat) -> CGSize { UIHostingController(rootView: view).sizeThatFits(in: CGSize(width: width, height: 1_000)) }
        let plain = size(words, 300), balanced = size(BalancedText { words }, 300)
        #expect(balanced.height == plain.height && balanced.width < plain.width * 0.8, "\(plain) \(balanced)")
        #expect(size(BalancedText { words }, 2_000) == size(words, 2_000))
    }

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
