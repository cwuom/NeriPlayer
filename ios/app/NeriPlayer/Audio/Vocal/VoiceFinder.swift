import CoreML
import Foundation

/// 听出人声在哪、有多响，空间音频靠它决定什么放在中间。
///
/// 计算量只有卡拉 OK 那份的十一分之一，下载也小得多。分得没有那么干净，所以不拿来放。只在一条线程上用
nonisolated final class VoiceFinder {
    struct Model: Sendable {
        struct Files: Codable, Sendable {
            var chip: VocalModelFiles.Chip
            /// 算一秒音乐要多少秒
            var cost: Double
            var revision: String
        }

        var url: URL
        var files: Files
    }

    static let rate = 44_100
    private static let shape = [1, 4, 2048, 256]

    private let network: HalfNetwork
    private let codec: OpaquePointer

    init(_ url: URL, on chip: VocalModelFiles.Chip) throws {
        network = try HalfNetwork(url, input: ("x", Self.shape), output: ("voice", Self.shape), units: chip == .neural ? .cpuAndNeuralEngine : .cpuAndGPU)
        codec = try Self.makeCodec()
    }

    /// 权重共用，可以放到另一条线程上
    init(sharing other: VoiceFinder) throws {
        network = try HalfNetwork(sharing: other.network)
        codec = try Self.makeCodec()
    }

    deinit { neri_voice_codec_destroy(codec) }

    private static func makeCodec() throws -> OpaquePointer {
        guard let codec = neri_voice_codec_create() else { throw ModelRecipe.Trouble.damaged }
        return codec
    }

    /// 一个窗口有多少帧
    var window: Int { Int(neri_voice_codec_window(codec)) }

    /// `music` 是双声道交错的一个窗口，不够长时后面要补零
    func separate(_ music: UnsafePointer<Float>, into vocals: UnsafeMutablePointer<Float>) throws {
        try network.run { neri_voice_codec_analyze(codec, music, $0) } take: { neri_voice_codec_synthesize(codec, $0, vocals) }
    }

    /// 算一秒音乐要多少秒
    func measure() throws -> Double {
        let music = (0..<window * 2).map { _ in Float.random(in: -0.2...0.2) }
        var vocals = music
        // 第一次要把模型送进芯片，不能算数
        try separate(music, into: &vocals)
        let costs = try (0..<3).map { _ in
            let start = ContinuousClock.now
            try separate(music, into: &vocals)
            return start.duration(to: .now) / .seconds(1) / (Double(window) / Double(Self.rate))
        }
        return costs.min()!
    }
}
