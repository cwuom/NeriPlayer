import CoreML
import Foundation
import OSLog

/// 人声分离的权重怎么下载、怎么拼成模型，再试出用哪种芯片跑
extension ModelInstaller where Model == VocalWorker.Model {
    static func vocal() -> ModelInstaller {
        let network = try? VocalNetwork()
        return ModelInstaller(Package(
            folder: "vocal", address: URL(string: "https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v4")!,
            files: network.map { [$0.source] } ?? [], load: { folder in network.flatMap { VocalPackage.load($0, folder) } }
        ) { folder in
            guard let network else { throw ModelRecipe.Trouble.damaged }
            return try await VocalPackage.build(network, in: folder)
        })
    }
}

private nonisolated enum VocalPackage {
    /// 应用怎么拼模型变了就加一。2：归一化换了更快的写法，算出来的和 1 一样
    private static let build = 2
    /// 这几版拼出来的都能用。权重装好以后就删了，只为快一点不值得让人重新下载
    private static let usable = 1...build
    private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "vocal")

    /// 分离一秒的歌最多花多少秒，再慢就跟不上播放了
    private static let limit = 0.7

    private static func revision(_ network: VocalNetwork, _ build: Int = build) -> String { "\(network.source.sha256.prefix(12))-\(build)" }
    private static func compiled(_ folder: URL) -> URL { folder.appending(path: "network.mlmodelc", directoryHint: .isDirectory) }
    private static func note(_ folder: URL) -> URL { folder.appending(path: "model.json") }

    static func load(_ network: VocalNetwork, _ folder: URL) -> VocalWorker.Model? {
        guard let data = try? Data(contentsOf: note(folder)), FileManager.default.fileExists(atPath: compiled(folder).path),
              let files = try? JSONDecoder().decode(VocalModelFiles.self, from: data), usable.contains(where: { files.revision == revision(network, $0) }) else { return nil }
        return .init(url: compiled(folder), files: files)
    }

    static func build(_ network: VocalNetwork, in folder: URL) async throws -> VocalWorker.Model {
        let began = ContinuousClock.now, weights = folder.appending(path: network.source.name)
        try network.source.verify(weights)
        let gammas = try network.readGammas(from: weights)
        let target = compiled(folder)
        try await network.recipe.compile(from: weights, to: target)
        var best: VocalModelFiles?, failure: (any Error)?
        for chip in [VocalModelFiles.Chip.neural, .graphics] {
            try Task.checkCancellation()
            var files = VocalModelFiles(gammas: gammas, bands: network.bands, chip: chip, cost: 0, revision: revision(network))
            let cost: Double
            do { cost = try VocalSeparator(model: target, files: files).measure() } catch {
                log.error("\(chip.rawValue, privacy: .public) failed: \(errorTrail(error), privacy: .public)")
                failure = error
                continue
            }
            log.notice("\(chip.rawValue, privacy: .public): \(String(format: "%.1f", 1 / cost), privacy: .public)x")
            files.cost = cost
            if cost < best?.cost ?? .infinity { best = files }
            // 神经网络芯片最省电，锁屏后也能用，够快就不看别的
            if chip == .neural, cost < 0.4 { break }
        }
        // 说太慢就要删掉下载好的文件。刚才也许正好有别的事占着，最快的那种芯片再量一次才算数
        if failure == nil, let known = best, known.cost >= limit {
            try Task.checkCancellation()
            do { best?.cost = min(known.cost, try VocalSeparator(model: target, files: known).measure()) } catch {
                log.error("\(known.chip.rawValue, privacy: .public) failed: \(errorTrail(error), privacy: .public)")
                failure = error
            }
        }
        guard let best, best.cost < limit else {
            try? FileManager.default.removeItem(at: target)
            // 有一种芯片没跑起来就不能说太慢，下载好的留着，还能再试
            throw failure ?? ModelRecipe.Trouble.tooSlow
        }
        try JSONEncoder().encode(best).write(to: note(folder), options: .atomic)
        log.notice("model is ready after \(began.duration(to: .now).description, privacy: .public)")
        return .init(url: target, files: best)
    }
}
