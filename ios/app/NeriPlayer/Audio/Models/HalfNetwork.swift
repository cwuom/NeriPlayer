import CoreML

/// 进出各一块半精度数字的网络，内存自己管，每次计算不重新申请。只在一条线程上用
nonisolated final class HalfNetwork {
    private let model: MLModel
    private let input: MLMultiArray
    private let output: MLMultiArray
    private let names: (input: String, output: String)
    private let options = MLPredictionOptions()

    init(_ url: URL, input: (name: String, shape: [Int]), output: (name: String, shape: [Int]), units: MLComputeUnits) throws {
        let configuration = MLModelConfiguration()
        configuration.computeUnits = units
        model = try MLModel(contentsOf: url, configuration: configuration)
        self.input = try MLMultiArray(shape: input.shape.map(NSNumber.init), dataType: .float16)
        self.output = try MLMultiArray(shape: output.shape.map(NSNumber.init), dataType: .float16)
        names = (input.name, output.name)
        options.outputBackings = [output.name: self.output]
    }

    /// `fill` 写进输入，算完以后 `take` 读走输出，都是紧挨着排的
    func run(fill: (UnsafeMutablePointer<UInt16>) throws -> Void, take: (UnsafePointer<UInt16>) throws -> Void) throws {
        try input.withUnsafeMutableBytes { bytes, _ in try fill(bytes.baseAddress!.assumingMemoryBound(to: UInt16.self)) }
        let result = try model.prediction(from: MLDictionaryFeatureProvider(dictionary: [names.input: input]), options: options)
        guard let made = result.featureValue(for: names.output)?.multiArrayValue, made.shape == output.shape, made.dataType == .float16 else { throw ModelRecipe.Trouble.damaged }
        // 系统没用我们给的内存时，行与行之间可能有空隙，要收紧
        if made !== output { made.transfer(to: output) }
        try output.withUnsafeBytes { bytes in try take(bytes.baseAddress!.assumingMemoryBound(to: UInt16.self)) }
    }
}
