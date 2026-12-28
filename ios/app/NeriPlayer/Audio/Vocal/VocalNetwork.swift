import CoreML
import Foundation

/// 人声分离网络：拼装配方，加上前后处理要的频带划分。由 tools/vocal-network.py 生成
nonisolated struct VocalNetwork: Sendable {
    var recipe: ModelRecipe
    private var layout: Layout

    private struct Layout: Decodable {
        /// 每个频带的 [起, 止) 频点
        var bands: [Int32]
        /// 归一化系数在权重文件里的位置和个数
        var gammas: [Int]
    }

    init(from bundle: Bundle = .main) throws {
        let data = try ModelRecipe.data("VocalNetwork", in: bundle)
        recipe = try PropertyListDecoder().decode(ModelRecipe.self, from: data)
        layout = try PropertyListDecoder().decode(Layout.self, from: data)
        guard recipe.sources.count == 1 else { throw ModelRecipe.Trouble.damaged }
    }

    var source: ModelRecipe.Source { recipe.sources[0] }
    var bands: [Int32] { layout.bands }

    func readGammas(from file: URL) throws -> [Float] {
        let weights = try Data(contentsOf: file, options: .alwaysMapped)
        return try stride(from: 0, to: layout.gammas.count, by: 2).flatMap { try weights.floats(layout.gammas[$0], layout.gammas[$0 + 1]) }
    }
}

/// 装好的模型：编译结果、归一化系数，和哪种芯片跑得动
nonisolated struct VocalModelFiles: Codable, Sendable {
    enum Chip: String, Codable, Sendable {
        /// 神经网络芯片，锁屏后照样能算，也最省电
        case neural
        /// 显卡。系统不让应用在后台用它
        case graphics
    }

    var gammas: [Float]
    var bands: [Int32]
    var chip: Chip
    /// 算一秒音乐要多少秒
    var cost: Double
    var revision: String
}

/// 算一个窗口的人声。只在一条线程上用
nonisolated final class VocalSeparator {
    private static let frames = 768

    private let network: HalfNetwork
    private let files: VocalModelFiles
    private var codecs: [Int: OpaquePointer] = [:]

    init(model url: URL, files: VocalModelFiles) throws {
        self.files = files
        let width = files.gammas.count
        network = try HalfNetwork(url, input: ("x", [1, width, Self.frames, 1]), output: ("mask", [1, width, Self.frames / 2, 1]), units: files.chip == .neural ? .cpuAndNeuralEngine : .cpuAndGPU)
    }

    deinit { codecs.values.forEach(neri_vocal_codec_destroy) }

    /// 一个窗口在这个采样率下有多少帧；不支持的采样率返回空
    static func window(rate: Int) -> Int? { rate == 44_100 ? 767 * 441 : rate == 48_000 ? 767 * 480 : nil }

    /// `music` 是双声道交错的一个窗口，只有前 `valid` 帧是真的声音，后面要补零
    func separate(_ music: UnsafePointer<Float>, valid: Int, rate: Int, into vocals: UnsafeMutablePointer<Float>) throws {
        let codec = try codec(rate)
        try network.run { neri_vocal_codec_analyze(codec, music, Int32(valid), $0) } take: { neri_vocal_codec_synthesize(codec, $0, vocals) }
    }

    private func codec(_ rate: Int) throws -> OpaquePointer {
        if let known = codecs[rate] { return known }
        guard let created = neri_vocal_codec_create(Int32(rate), files.bands, Int32(files.bands.count / 2), files.gammas) else { throw ModelRecipe.Trouble.damaged }
        codecs[rate] = created
        return created
    }

    /// 用一段随机的声音量一量速度：算一秒音乐要多少秒
    func measure() throws -> Double {
        let window = Self.window(rate: 44_100)!
        let music = (0..<window * 2).map { _ in Float.random(in: -0.2...0.2) }
        var vocals = [Float](repeating: 0, count: window * 2)
        // 第一次要把模型送进芯片，不能算数
        try separate(music, valid: window, rate: 44_100, into: &vocals)
        func once() throws -> Double {
            let start = ContinuousClock.now
            try separate(music, valid: window, rate: 44_100, into: &vocals)
            return start.duration(to: .now) / .seconds(1) / (Double(window) / 44_100)
        }
        // 旁边正好有别的事时会慢，取快的那次。慢得离谱就不用再量了，免得手机白白发热
        let first = try once()
        return first > 2 ? first : min(first, try once())
    }
}
