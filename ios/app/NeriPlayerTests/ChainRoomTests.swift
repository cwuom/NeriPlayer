import Foundation
import Testing
@testable import NeriPlayer

/// 模组的效果链从计划到真正改变声音。均衡、增益这些环节本身由安卓那边测过
nonisolated struct ChainRoomTests {
    /// 种类的编号见 AudioNodeKind，0 是增益
    private static let gain: Float = 0

    private func node(_ decibels: Float, kind: Float = gain) -> [Float] {
        var values = [Float](repeating: 0, count: ChainRoom.Plan.stride)
        (values[0], values[1], values[2], values[3]) = (kind, 1, 1, decibels)
        return values
    }

    private final class Song {
        let processor: SoundProcessor
        init(_ target: SoundTarget, prepared: Bool = true) {
            processor = SoundProcessor(target: target, origin: .other, shiftsPitch: false)
            if prepared { processor.prepare(sampleRate: 48_000, maxFrames: 1024, prior: .init()) }
        }

        /// 放一段正弦波，返回最后四分之一变了多少分贝
        func play(_ seconds: Double, channels: Int = 2) -> Double {
            let frames = Int(48_000 * seconds) / 1024 * 1024
            let source = (0..<frames).map { Float(0.1 * sin(2 * .pi * 1_000 * Double($0) / 48_000)) }
            var copies = [[Float]](repeating: source, count: channels)
            for start in stride(from: 0, to: frames, by: 1024) {
                var blocks = copies.map { Array($0[start..<start + 1024]) }
                var pointers: [UnsafeMutablePointer<Float>] = []
                for index in blocks.indices { blocks[index].withUnsafeMutableBufferPointer { pointers.append($0.baseAddress!) } }
                pointers.withUnsafeBufferPointer { processor.process(channels: $0.baseAddress!, count: channels, stride: 1, frames: 1024) }
                for index in blocks.indices { copies[index].replaceSubrange(start..<start + 1024, with: blocks[index]) }
            }
            func power(_ samples: ArraySlice<Float>) -> Double { samples.reduce(0) { $0 + Double($1) * Double($1) } }
            return 10 * log10(power(copies[0].suffix(frames / 4)) / power(source.suffix(frames / 4)))
        }
    }

    @Test func aPlanChangesTheSoundFromTheFirstBlockOn() {
        let target = SoundTarget(), room = target.chains
        #expect(room.status().reason == "none")
        room.publish(.init(layout: node(-12), owners: ["a"]))
        #expect(room.status().reason == "idle", "还没有歌在放")
        let song = Song(target)
        #expect(abs(song.play(0.05) + 12) < 0.1)
        let status = room.status()
        #expect(status.reason == nil && status.heard == ["a"] && status.left.isEmpty)
    }

    @Test func newValuesAndNewModsReachTheSongThatIsPlaying() {
        let target = SoundTarget(), room = target.chains, song = Song(target)
        #expect(abs(song.play(0.1)) < 0.05)
        room.publish(.init(layout: node(-6), owners: ["a"]))
        _ = room.status()
        #expect(abs(song.play(0.5) + 6) < 0.1)
        room.publish(.init(layout: node(-3), owners: ["a"]))
        _ = room.status()
        #expect(abs(song.play(0.5) + 3) < 0.1)
        room.publish(.init(layout: node(-3) + node(-6), owners: ["a", "b"]))
        _ = room.status()
        #expect(abs(song.play(0.5) + 9) < 0.1)
        #expect(room.status().heard == ["a", "b"])
        room.publish(nil)
        _ = room.status()
        #expect(abs(song.play(0.5)) < 0.1)
        #expect(room.status().reason == "none")
    }

    @Test func aSongWithMoreChannelsIsLeftAlone() {
        let target = SoundTarget(), room = target.chains
        room.publish(.init(layout: node(-12), owners: ["a"]))
        #expect(abs(Song(target).play(0.1, channels: 6)) < 0.05)
        let song = Song(target)
        _ = song.play(0.1, channels: 6)
        #expect(room.status().reason == "format")
    }

    @Test func aChainThatCannotBeBuiltIsReported() {
        let target = SoundTarget(), room = target.chains, song = Song(target)
        room.publish(.init(layout: node(0, kind: 99), owners: ["a"]))
        #expect(room.status().reason == "overload")
        #expect(abs(song.play(0.1)) < 0.05)
        // 一个建不出来，不连累另一个
        room.publish(.init(layout: node(0, kind: 99) + node(-6), owners: ["a", "b"]))
        _ = room.status()
        #expect(abs(song.play(0.5) + 6) < 0.1)
        let status = room.status()
        #expect(status.heard == ["b"] && status.left == ["a"])
    }

    @Test func songsComeAndGoWhileThePlanKeepsChanging() async {
        let target = SoundTarget(), room = target.chains
        await withTaskGroup(of: Void.self) { group in
            for _ in 0..<3 {
                group.addTask { for _ in 0..<30 { _ = Song(target).play(0.05) } }
            }
            group.addTask {
                for turn in 0..<400 {
                    let layout = (0..<turn % 4).flatMap { _ in self.node(Float(turn % 12) - 12) }
                    room.publish(layout.isEmpty ? nil : .init(layout: layout, owners: .init(repeating: "a", count: turn % 4)))
                    _ = room.status()
                }
            }
        }
        #expect(room.status().reason != "overload")
    }

    @Test func theEarHandsOverWhatIsPlaying() throws {
        let ear = SoundEar()
        ear.prepare(sampleRate: 48_000)
        var left = (0..<2_048).map { Float($0) / 4_096 }, right = left.map { -$0 / 2 }
        func write(at seconds: Double) {
            left.withUnsafeMutableBufferPointer { l in
                right.withUnsafeMutableBufferPointer { r in
                    [l.baseAddress!, r.baseAddress!].withUnsafeBufferPointer { ear.process(channels: $0.baseAddress!, count: 2, stride: 1, frames: 2_048, at: seconds) }
                }
            }
        }
        let samples = UnsafeMutablePointer<Float>.allocate(capacity: SoundEar.piece)
        defer { samples.deallocate() }
        write(at: 1)
        #expect(ear.read(into: samples) == nil, "没有人听的时候不留")
        ear.listen(true)
        write(at: 2)
        let piece = try #require(ear.read(into: samples))
        #expect(piece.count == 2_048 && piece.seconds == 2 && piece.sampleRate == 48_000)
        #expect(abs(samples[1_024] - (left[1_024] + right[1_024]) / 2) < 0.00001)
        #expect(ear.read(into: samples) == nil)
    }
}
