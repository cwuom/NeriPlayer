import Foundation
import NeriCore
import Testing
@testable import NeriPlayer

@Suite("高潮与律动")
struct ChorusTests {
    private func insight(_ marks: [ChorusMark], moods: [String] = ["passionate"], isTentative: Bool = false) -> SongInsight {
        SongInsight(
            moods: moods.map { MoodWeight(mood: $0, weight: 1 / Float(moods.count)) }, tags: [], bpm: 0, chorus: marks,
            isChorusTentative: isTentative, usesPlatform: true, usesAnalysis: false
        )
    }

    private func mark(_ start: Int64, _ end: Int64, _ peak: Int64 = -1) -> ChorusMark { ChorusMark(startMs: start, endMs: end, peakMs: peak) }

    @Test("主高潮隆得最高，其余的矮一半")
    func mainStandsOut() throws {
        let swell = try #require(ChorusSwell(insight([mark(60_000, 80_000, 65_000), mark(120_000, 140_000)]), durationMs: 200_000))
        func top(_ range: ClosedRange<Double>) -> Double { stride(from: range.lowerBound, through: range.upperBound, by: 0.001).map { swell.lift(at: $0, progress: 0, phase: 0, shoulder: 0.02) }.max()! }
        #expect(abs(top(0.3...0.4) - 1) < 0.02)
        #expect(abs(top(0.6...0.7) - 0.5) < 0.02)
        #expect(top(0...0.2) == 0)
        #expect(swell.isStill(at: 0.1, shoulder: 0.02))
        #expect(!swell.isStill(at: 0.35, shoulder: 0.02))
    }

    @Test("颠倒、过长和没有时长的都不画")
    func nonsenseIsIgnored() {
        #expect(ChorusSwell(insight([mark(80_000, 60_000)]), durationMs: 200_000) == nil)
        #expect(ChorusSwell(insight([mark(0, 150_000)]), durationMs: 200_000) == nil)
        #expect(ChorusSwell(insight([mark(0, 50_000)]), durationMs: 0) == nil)
        #expect(ChorusSwell(insight([]), durationMs: 200_000) == nil)
        #expect(ChorusSwell(nil, durationMs: 200_000) == nil)
    }

    @Test("重叠的两处各占一段")
    func overlapsAreSplit() throws {
        let swell = try #require(ChorusSwell(insight([mark(100_000, 130_000), mark(90_000, 110_000), mark(125_000, 150_000)]), durationMs: 200_000))
        #expect(swell.others.map(\.end).first == 0.5)
        #expect(swell.others.map(\.start).last == 0.65)
    }

    @Test("点隆起的地方从头放，已经在里面时不吸附")
    func tapsSnapToTheStart() throws {
        let swell = try #require(ChorusSwell(insight([mark(60_000, 80_000)]), durationMs: 200_000))
        #expect(swell.target(of: 0.35, playing: 0.1) == 0.3)
        #expect(swell.target(of: 0.35, playing: 0.32) == 0.35)
        #expect(swell.target(of: 0.6, playing: 0.1) == 0.6)
    }

    @Test("颜色的位置从左到右不回头", arguments: [[(0, 20_000)], [(180_000, 200_000)], [(60_000, 70_000), (71_000, 80_000), (20_000, 40_000)]] as [[(Int64, Int64)]])
    func stopsNeverGoBack(spans: [(Int64, Int64)]) throws {
        let swell = try #require(ChorusSwell(insight(spans.map { mark($0.0, $0.1) }, moods: ["sad", "calm"]), durationMs: 200_000))
        let stops = swell.stops(shoulder: 0.025).map(\.at)
        #expect(stops.first == 0 && stops.last == 1)
        #expect(zip(stops, stops.dropFirst()).allSatisfy { $0 <= $1 })
    }

    // MARK: 音量和鼓点

    /// 每半秒敲一下的声音，按播放器送来的大小一段段喂进去
    private func drums(_ pulse: SoundPulse, seconds: Double, from: Double = 0) {
        let rate = 48_000.0, frames = 4096
        pulse.prepare(sampleRate: rate)
        var at = 0
        while Double(at) / rate < seconds {
            var samples = (0..<frames).map { index -> Float in
                let time = Double(at + index) / rate, since = time.truncatingRemainder(dividingBy: 0.5)
                return Float(sin(time * 2 * .pi * 110) * (0.02 + 0.7 * exp(-since * 18)))
            }
            samples.withUnsafeMutableBufferPointer { buffer in
                var channel = buffer.baseAddress!
                pulse.process(channels: &channel, count: 1, stride: 1, frames: frames, at: from + Double(at) / rate)
            }
            at += frames
        }
    }

    @Test("每一下鼓点都认得出来")
    func beatsAreFound() {
        let pulse = SoundPulse()
        drums(pulse, seconds: 4)
        let beats = stride(from: 1.0, to: 3.9, by: 1.0 / 60).map { pulse.moment(from: $0 - 1.0 / 60, to: $0).beat }
        let hits = zip(beats, beats.dropFirst()).filter { $0 < 0.8 && $1 >= 0.8 }.count
        #expect((5...6).contains(hits))
    }

    @Test("安静时没有鼓点，没播到的时刻不提前露出来")
    func silenceIsStill() {
        let pulse = SoundPulse()
        drums(pulse, seconds: 2)
        #expect(pulse.moment(from: 5, to: 5.02).level == 0)
        #expect(pulse.moment(from: -1, to: -0.5).beat == 0)
        // 往回拖以后，留下的是新的一段
        drums(pulse, seconds: 1, from: 0)
        #expect(pulse.moment(from: 0.48, to: 0.52).beat > 0.5)
    }
}
