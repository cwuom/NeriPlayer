import Accelerate
import Foundation

/// 播放器和自己各解各的。大多数格式一个采样都不差，个别会错开一点。
/// 拿播放器放出来的一小段和自己解出来的比一比，算出差多少
nonisolated enum DecoderMatch {
    static func find(_ probe: VocalFeed.Probe, in decoder: SongDecoder, rate: Int) throws -> VocalFeed.Match {
        guard isLoud(probe.samples) else { return .quiet }
        // 先在附近找。长短不一的 MP3 跳转以后能差出大半秒，附近没有再找远一点
        for reach in [2205, 2 * rate] {
            let count = VocalFeed.probeFrames + 2 * reach
            var stereo = [Float](repeating: 0, count: count * 2)
            _ = try stereo.withUnsafeMutableBufferPointer { try decoder.read(from: probe.frame - Int64(reach), count: count, into: $0.baseAddress!) }
            if let place = offset(of: probe.samples, in: (0..<count).map { stereo[2 * $0] }) { return .shift(Int64(place - reach)) }
        }
        return .lost
    }

    private static func isLoud(_ samples: [Float]) -> Bool {
        var energy: Float = 0
        vDSP_svesq(samples, 1, &energy, vDSP_Length(samples.count))
        return energy > 1e-6 * Float(samples.count)
    }

    /// `part` 和 `whole` 里从哪里开始的一段一样。太安静或者对不上返回空
    static func offset(of part: [Float], in whole: [Float]) -> Int? {
        let size = vDSP_Length(part.count), lags = whole.count - part.count + 1
        var energy: Float = 0
        vDSP_svesq(part, 1, &energy, size)
        guard lags > 0, isLoud(part) else { return nil }
        var products = [Float](repeating: 0, count: lags)
        vDSP_conv(whole, 1, part, 1, &products, 1, vDSP_Length(lags), size)
        var running: Float = 0
        vDSP_svesq(whole, 1, &running, size)
        var best = (score: -Float.infinity, index: 0)
        let center = (lags - 1) / 2
        var middle: Float = 0
        for lag in 0..<lags {
            if lag > 0 { running += whole[lag + part.count - 1] * whole[lag + part.count - 1] - whole[lag - 1] * whole[lag - 1] }
            // 歌尾和停顿处没有声音，除以接近零的数会得出很高的分
            let score = running > energy * 0.1 ? products[lag] / (running * energy).squareRoot() : 0
            if lag == center { middle = score }
            if score > best.score { best = (score, lag) }
        }
        guard best.score > 0.9 else { return nil }
        // 音高稳定的地方错开一个周期也很像，差不多好时相信没有错开
        return middle > best.score * 0.9999 ? center : best.index
    }
}
