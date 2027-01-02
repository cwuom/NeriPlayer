import Foundation

/// 一份摆法里要提前知道的
nonisolated struct SpatialFacts: Equatable, Sendable {
    /// 算它的那份声音有多长
    let seconds: Double
    /// 原曲已经很宽，自动时原样铺开
    let isPlain: Bool

    /// 坏了的、别的版本算的是空的
    init?(_ map: Data) {
        var found = NeriSpatialFacts()
        let isReadable = map.withUnsafeBytes { bytes in
            bytes.bindMemory(to: UInt8.self).baseAddress.map { neri_spatial_map_read($0, Int32(bytes.count), &found) } ?? false
        }
        guard isReadable else { return nil }
        (seconds, isPlain) = (found.seconds, found.isPlain)
    }

    /// 同一首歌的另一个版本，摆法对不上
    func fits(_ seconds: Double) -> Bool { abs(self.seconds - seconds) < 3 }

    /// 坏了的、对不上的都不用，原样铺开
    static func usable(_ map: Data?, for seconds: Double) -> Data? { map.flatMap { Self($0)?.fits(seconds) == true ? $0 : nil } }
}
