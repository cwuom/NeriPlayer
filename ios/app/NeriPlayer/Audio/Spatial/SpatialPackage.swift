import Foundation

/// 认出六种乐器各占多少的小网络，核对过的
nonisolated struct SpatialNetwork: Sendable { let file: URL }

/// 空间音频的模型怎么下载。只有一个文件，不用编译，在后台也能装好
extension ModelInstaller where Model == SpatialNetwork {
    static func spatial(folder: String = "spatial-network", transfer: ModelTransfer = .shared) -> ModelInstaller {
        ModelInstaller(Package(
            folder: folder, address: URL(string: "https://github.com/cwuom/NeriPlayer/releases/download/spatial-audio-v1")!,
            files: [SpatialPackage.network], needsForeground: false, load: SpatialPackage.load
        ) { try SpatialPackage.build(in: $0) }, transfer: transfer)
    }
}

nonisolated enum SpatialPackage {
    static let network = ModelRecipe.Source(name: "nsa-stems-v1.bin", size: 931_022, sha256: "b491e33f4d6898b463d2b1a1d17ead54b7bb2a71259a7ed5d8494297875751fc")

    /// 名字里带着是哪一份，换了模型旧的就不再用
    static func place(in folder: URL) -> URL { folder.appending(path: "\(network.sha256.prefix(16)).bin") }

    static func load(_ folder: URL) -> SpatialNetwork? {
        let file = place(in: folder)
        return (try? file.resourceValues(forKeys: [.fileSizeKey]))?.fileSize == network.size ? SpatialNetwork(file: file) : nil
    }

    static func build(in folder: URL) throws -> SpatialNetwork {
        let fresh = folder.appending(path: network.name), file = place(in: folder)
        try network.verify(fresh)
        try? FileManager.default.removeItem(at: file)
        try FileManager.default.moveItem(at: fresh, to: file)
        return SpatialNetwork(file: file)
    }
}
