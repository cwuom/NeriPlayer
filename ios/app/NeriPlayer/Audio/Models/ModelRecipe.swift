import CoreML
import CryptoKit
import Foundation

/// 一个 Core ML 网络的说明书。应用里只有结构和拼装配方，权重来自发布页上公开的文件，
/// 下载核对后在手机上拼成模型。由 tools/ 里的脚本生成
nonisolated struct ModelRecipe: Decodable, Sendable {
    struct Source: Decodable, Sendable {
        var name: String
        var size: Int
        var sha256: String

        func verify(_ file: URL) throws { try ModelRecipe.verify(file, size: size, sha256: sha256) }
    }

    enum Trouble: Error { case damaged, noRoom, tooSlow }

    /// 每段权重从哪里来，和 tools/network_recipe.py 一致
    private enum Kind: Int { case copy, halve, table, scale, swap }

    /// 能用这份配方的文件，几份的结构完全一样
    var sources: [Source]
    var manifest: String
    var graph: Data
    var tables: Data
    var weightsVersion: UInt32
    var weightsSize: Int
    /// 每段七个数：说明的位置、数据的位置、个数、来路、来源位置，和两个看来路而定的参数
    var blobs: [Int]

    static func data(_ name: String, in bundle: Bundle) throws -> Data {
        guard let url = bundle.url(forResource: name, withExtension: "plist") else { throw Trouble.damaged }
        return try Data(contentsOf: url)
    }

    /// 核对整个文件，一次只读一小块
    static func verify(_ file: URL, size: Int, sha256: String) throws {
        let handle = try FileHandle(forReadingFrom: file)
        defer { try? handle.close() }
        var hash = SHA256(), count = 0
        while let part = try autoreleasepool(invoking: { try handle.read(upToCount: 1 << 20) }), !part.isEmpty {
            try Task.checkCancellation()
            hash.update(data: part)
            count += part.count
        }
        guard count == size, hash.finalize().map({ String(format: "%02x", $0) }).joined() == sha256 else { throw Trouble.damaged }
    }

    /// 在 `folder` 里拼出一个 .mlpackage，返回它的位置
    func assemble(from file: URL, in folder: URL) throws -> URL {
        let package = folder.appending(path: "network.mlpackage", directoryHint: .isDirectory)
        let inner = package.appending(path: "Data/com.apple.CoreML", directoryHint: .isDirectory)
        try? FileManager.default.removeItem(at: package)
        try FileManager.default.createDirectory(at: inner.appending(path: "weights"), withIntermediateDirectories: true)
        try Data(manifest.utf8).write(to: package.appending(path: "Manifest.json"))
        try (graph as NSData).decompressed(using: .zlib).write(to: inner.appending(path: "model.mlmodel"))
        let known = try (tables as NSData).decompressed(using: .zlib) as Data
        let weights = try Data(contentsOf: file, options: .alwaysMapped)
        let target = inner.appending(path: "weights/weight.bin")
        guard FileManager.default.createFile(atPath: target.path, contents: nil) else { throw Trouble.noRoom }
        let output = try FileHandle(forWritingTo: target)
        defer { try? output.close() }
        var writer = Writer(output: output)
        try writer.pad(to: 64) { $0.append(UInt32(blobs.count / 7)); $0.append(weightsVersion) }
        for index in stride(from: 0, to: blobs.count, by: 7) {
            try Task.checkCancellation()
            let (at, start, count, from) = (blobs[index], blobs[index + 1], blobs[index + 2], blobs[index + 4])
            let (first, second) = (blobs[index + 5], blobs[index + 6])
            try writer.pad(to: at)
            try writer.pad(to: start) {
                $0.append(0xDEAD_BEEF as UInt32)
                $0.append(1 as UInt32)
                $0.append(UInt64(count * 2))
                $0.append(UInt64(start))
            }
            switch Kind(rawValue: blobs[index + 3]) {
            case .copy: try writer.write(weights.part(from, count * 2))
            case .halve: try writer.write(Self.halves(weights.floats(from, count)))
            case .table: try writer.write(known.part(from, count * 2))
            case .scale: try writer.write(Self.scaled(weights.part(from, count), by: weights.floats(second, first)))
            case .swap: try writer.write(Self.halves(Self.swapped(weights.floats(from, count), first, second)))
            case nil: throw Trouble.damaged
            }
        }
        try writer.pad(to: weightsSize)
        try writer.flush()
        return package
    }

    /// 拼好并编译成芯片能用的样子，放到 `target`
    func compile(from weights: URL, to target: URL) async throws {
        let package = try assemble(from: weights, in: target.deletingLastPathComponent())
        defer { try? FileManager.default.removeItem(at: package) }
        let made = try await MLModel.compileModel(at: package)
        try? FileManager.default.removeItem(at: target)
        try FileManager.default.moveItem(at: made, to: target)
    }

    private static func halves(_ values: [Float]) -> Data { values.map(Float16.init).withUnsafeBytes { Data($0) } }

    /// 8 位整数，每行乘自己的系数
    private static func scaled(_ data: Data, by scales: [Float]) throws -> Data {
        guard !scales.isEmpty, data.count % scales.count == 0 else { throw Trouble.damaged }
        let columns = data.count / scales.count
        return data.withUnsafeBytes { bytes in
            let values = bytes.bindMemory(to: Int8.self)
            return halves(values.indices.map { Float(values[$0]) * scales[$0 / columns] })
        }
    }

    /// 每 `rows` × `columns` 个数转置一次
    private static func swapped(_ values: [Float], _ rows: Int, _ columns: Int) throws -> [Float] {
        let size = rows * columns
        guard size > 0, values.count % size == 0 else { throw Trouble.damaged }
        return values.indices.map { index in
            let at = index % size
            return values[index - at + at % rows * columns + at / rows]
        }
    }

    private struct Writer {
        let output: FileHandle
        var buffer = Data()
        var position = 0

        mutating func write(_ data: Data) throws {
            buffer.append(data)
            position += data.count
            if buffer.count > 4 << 20 { try flush() }
        }

        /// 先写 `head`，再用零补到指定位置
        mutating func pad(to end: Int, head: (inout Data) -> Void = { _ in }) throws {
            var part = Data()
            head(&part)
            guard position + part.count <= end else { throw Trouble.damaged }
            part.append(Data(count: end - position - part.count))
            try write(part)
        }

        mutating func flush() throws {
            try output.write(contentsOf: buffer)
            buffer.removeAll(keepingCapacity: true)
        }
    }
}

nonisolated extension Data {
    fileprivate mutating func append(_ value: some FixedWidthInteger) { Swift.withUnsafeBytes(of: value.littleEndian) { append(contentsOf: $0) } }

    fileprivate func part(_ from: Int, _ count: Int) throws -> Data {
        guard from >= 0, count >= 0, from + count <= self.count else { throw ModelRecipe.Trouble.damaged }
        return self[startIndex + from..<startIndex + from + count]
    }

    func floats(_ from: Int, _ count: Int) throws -> [Float] {
        try part(from, count * 4).withUnsafeBytes { bytes in (0..<count).map { bytes.loadUnaligned(fromByteOffset: $0 * 4, as: Float.self) } }
    }
}
