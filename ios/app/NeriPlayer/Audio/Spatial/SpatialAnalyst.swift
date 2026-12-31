import Foundation

/// 把一首歌从头分离一遍人声，边分离边算出空间摆法。只留几秒的声音在内存里，不落盘，算完就没有了
nonisolated final class SpatialAnalyst {
    enum Trouble: Error { case unavailable, incomplete }

    /// 窗口之间只重叠一点，取各自中间那段接起来：这里只看人声在哪、有多响，不会真的放出来
    private static let overlap = 10

    private let separator: VocalSeparator

    init(model: VocalWorker.Model) throws { separator = try VocalSeparator(model: model.url, files: model.files) }

    /// `seconds` 是标的时长，文件提前断掉的不要。每个窗口之前问一次 `check`，它出错就不算了。一点声音都没有时返回空
    func analyze(_ source: SongSource, seconds: Double, check: () throws -> Void) throws -> SpatialStore.Result? {
        let rate = try Self.rate(of: source), decoder = try SongDecoder(source, rate: rate) { false }
        guard let window = VocalSeparator.window(rate: rate), let core = neri_spatial_analysis_create(Double(rate)) else { throw Trouble.unavailable }
        defer { neri_spatial_analysis_destroy(core) }
        var music = [Float](repeating: 0, count: window * 2), vocals = music
        let edge = window * Self.overlap / 200, step = window - 2 * edge
        var start: Int64 = 0, end = 0
        while true {
            try check()
            let valid = try autoreleasepool { try music.withUnsafeMutableBufferPointer { try decoder.read(from: start, count: window, into: $0.baseAddress!) } }
            guard valid > 0 else { break }
            try separator.separate(music, valid: valid, rate: rate, into: &vocals)
            // 第一个窗口的开头和最后一个窗口的结尾没有别的窗口来接
            let isLast = valid < window, from = start == 0 ? 0 : edge, to = isLast ? valid : window - edge
            if to > from {
                music.withUnsafeBufferPointer { music in
                    vocals.withUnsafeBufferPointer { neri_spatial_analysis_push(core, music.baseAddress! + 2 * from, $0.baseAddress! + 2 * from, Int32(to - from)) }
                }
            }
            end = Int(start) + valid
            if isLast { break }
            start += Int64(step)
        }
        guard Double(end) / Double(rate) > seconds * 0.9 else { throw Trouble.incomplete }
        var keeps = false
        let count = neri_spatial_analysis_finish(core, &keeps)
        guard count > 0 else { return nil }
        return keeps ? .map(Data(bytes: neri_spatial_analysis_data(core), count: Int(count))) : .keepsOriginal
    }

    /// 模型只认两种采样率，更高的由解码器先降下来。摆法按秒和赫兹记，和播放哪种音质无关
    private static func rate(of source: SongSource) throws -> Int {
        let own = try SongDecoder(source) { false }.rate
        return own % 44_100 == 0 || 44_100 % own == 0 ? 44_100 : 48_000
    }
}
