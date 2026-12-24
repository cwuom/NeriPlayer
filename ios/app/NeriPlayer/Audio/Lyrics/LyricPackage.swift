import CoreML
import Foundation
import OSLog

/// 装好的对齐模型：两个听法不同的网络和一张读音表
nonisolated struct LyricModelFiles: Codable, Sendable {
    var folder: URL?
    var revision: String

    static let listeners = 2
    func network(_ listener: Int) -> URL { folder!.appending(path: "listener\(listener).mlmodelc", directoryHint: .isDirectory) }
    var readings: URL { folder!.appending(path: "readings.bin") }
}

/// 逐字对齐的模型怎么下载、怎么拼
extension ModelInstaller where Model == LyricModelFiles {
    static func lyrics() -> ModelInstaller {
        let recipe = try? PropertyListDecoder().decode(ModelRecipe.self, from: ModelRecipe.data("LyricNetwork", in: .main))
        let files = recipe.map { $0.sources + [LyricPackage.readings] } ?? []
        return ModelInstaller(Package(
            folder: "lyric-align", address: URL(string: "https://github.com/cwuom/NeriPlayer/releases/download/lyric-alignment-v3")!,
            files: files, load: { folder in recipe.flatMap { LyricPackage.load($0, folder) } }
        ) { folder in
            guard let recipe else { throw ModelRecipe.Trouble.damaged }
            return try await LyricPackage.build(recipe, in: folder)
        })
    }
}

private nonisolated enum LyricPackage {
    static let readings = ModelRecipe.Source(name: "nla-pron-v3.bin", size: 3_989_904, sha256: "4dc5fb94d7d2d56cf6fe17abac1a05d048e936a04ee8e3ca57706a7baae10c56")
    /// 应用怎么拼模型变了就加一，旧的自动重装
    private static let build = 1

    private static func revision(_ recipe: ModelRecipe) -> String { (recipe.sources + [readings]).map { String($0.sha256.prefix(8)) }.joined(separator: "-") + "-\(build)" }
    private static func note(_ folder: URL) -> URL { folder.appending(path: "model.json") }

    static func load(_ recipe: ModelRecipe, _ folder: URL) -> LyricModelFiles? {
        guard let data = try? Data(contentsOf: note(folder)), var files = try? JSONDecoder().decode(LyricModelFiles.self, from: data), files.revision == revision(recipe) else { return nil }
        // 应用每次更新，数据文件夹的位置都会变
        files.folder = folder
        let needed = (0..<LyricModelFiles.listeners).map(files.network) + [files.readings]
        return needed.allSatisfy { FileManager.default.fileExists(atPath: $0.path) } ? files : nil
    }

    static func build(_ recipe: ModelRecipe, in folder: URL) async throws -> LyricModelFiles {
        var files = LyricModelFiles(revision: revision(recipe))
        try JSONEncoder().encode(files).write(to: note(folder), options: .atomic)
        files.folder = folder
        for (listener, source) in recipe.sources.enumerated() {
            let weights = folder.appending(path: source.name)
            try source.verify(weights)
            try await recipe.compile(from: weights, to: files.network(listener))
        }
        // 读音表原样使用，放到最后，前面出错重来时它还在
        let table = folder.appending(path: readings.name)
        try readings.verify(table)
        try? FileManager.default.removeItem(at: files.readings)
        try FileManager.default.moveItem(at: table, to: files.readings)
        return files
    }
}
