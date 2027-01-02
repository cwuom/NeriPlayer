import CoreML
import Foundation
import OSLog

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
    fileprivate func measure() throws -> Double {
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

/// 权重怎么下载、怎么拼成模型，再试出用哪种芯片跑
extension ModelInstaller where Model == VoiceFinder.Model {
    static func voice() -> ModelInstaller {
        let recipe = try? PropertyListDecoder().decode(ModelRecipe.self, from: ModelRecipe.data("VoiceNetwork", in: .main))
        return ModelInstaller(Package(
            folder: "voice", address: URL(string: "https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v4")!,
            files: recipe?.sources ?? [], load: { folder in recipe.flatMap { VoicePackage.load($0, folder) } }
        ) { folder in
            guard let recipe else { throw ModelRecipe.Trouble.damaged }
            return try await VoicePackage.build(recipe, in: folder)
        })
    }
}

nonisolated enum VoicePackage {
    /// 应用怎么拼模型变了就加一
    private static let build = 1
    private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "voice")

    private static func revision(_ recipe: ModelRecipe) -> String { "\(recipe.sources[0].sha256.prefix(12))-\(build)" }
    private static func compiled(_ folder: URL) -> URL { folder.appending(path: "network.mlmodelc", directoryHint: .isDirectory) }
    private static func note(_ folder: URL) -> URL { folder.appending(path: "model.json") }

    static func load(_ recipe: ModelRecipe, _ folder: URL) -> VoiceFinder.Model? {
        guard let data = try? Data(contentsOf: note(folder)), FileManager.default.fileExists(atPath: compiled(folder).path),
              let files = try? JSONDecoder().decode(VoiceFinder.Model.Files.self, from: data), files.revision == revision(recipe) else { return nil }
        return .init(url: compiled(folder), files: files)
    }

    static func build(_ recipe: ModelRecipe, in folder: URL) async throws -> VoiceFinder.Model {
        let weights = folder.appending(path: recipe.sources[0].name), target = compiled(folder)
        try recipe.sources[0].verify(weights)
        try await recipe.compile(from: weights, to: target)
        let best = try fastest(target) { try VoiceFinder(target, on: $0).measure() }
        let files = VoiceFinder.Model.Files(chip: best.chip, cost: best.cost, revision: revision(recipe))
        try JSONEncoder().encode(files).write(to: note(folder), options: .atomic)
        return .init(url: target, files: files)
    }

    /// 每种芯片各试一次，挑快的。都跑不起来时只删 `target` 这一份拼好的，旁边下载好的留着，下次不用重下
    static func fastest(_ target: URL, measure: (VocalModelFiles.Chip) throws -> Double) throws -> (chip: VocalModelFiles.Chip, cost: Double) {
        var best: (chip: VocalModelFiles.Chip, cost: Double)?, failure: (any Error)?
        for chip in [VocalModelFiles.Chip.neural, .graphics] {
            try Task.checkCancellation()
            do {
                let cost = try measure(chip)
                log.notice("\(chip.rawValue, privacy: .public): \(String(format: "%.1f", 1 / cost), privacy: .public)x")
                if cost < best?.cost ?? .infinity { best = (chip, cost) }
                // 神经网络芯片最省电，锁屏后也能用，够快就不看别的
                if cost < 0.1 { break }
            } catch {
                log.error("\(chip.rawValue, privacy: .public) failed: \(errorTrail(error), privacy: .public)")
                failure = error
            }
        }
        guard let best else {
            try? FileManager.default.removeItem(at: target)
            throw failure ?? ModelRecipe.Trouble.damaged
        }
        return best
    }
}
