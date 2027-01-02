import Foundation

/// 从头听一遍这首歌，算出空间摆法。每凑够几秒就算掉，不留声音，也不落盘
nonisolated enum SpatialAnalyst {
    enum Trouble: Error { case unavailable, incomplete, silent, tooLong }

    private static let rate = 44_100
    private static let block = 65_536
    /// 认乐器的小网络分给几个线程，再多就轮到能效核了
    private static let lanes: Int32 = 2
    /// 半小时以上的不是歌
    static let longest = 30.0 * 60

    /// `seconds` 是标的时长，文件提前断掉的不要。网络每首歌重新读一次，不在内存里留着。任务取消时尽快停下
    @concurrent static func analyze(_ source: SongSource, seconds: Double, network file: URL) async throws -> Data {
        guard seconds < longest else { throw Trouble.tooLong }
        // 摆法按秒和赫兹记，和播放哪种音质、哪种采样率无关
        let decoder = try SongDecoder(source, rate: rate) { false }, network = try Data(contentsOf: file)
        guard let core = network.withUnsafeBytes({ neri_spatial_analysis_create(Double(rate), $0.bindMemory(to: UInt8.self).baseAddress!, Int32($0.count), lanes) }) else { throw Trouble.unavailable }
        defer { neri_spatial_analysis_destroy(core) }
        var music = [Float](repeating: 0, count: block * 2), heard: Int64 = 0, got = block
        while got == block {
            try Task.checkCancellation()
            got = try autoreleasepool { try music.withUnsafeMutableBufferPointer { try decoder.read(from: heard, count: block, into: $0.baseAddress!) } }
            guard neri_spatial_analysis_push(core, music, Int32(got)) else { throw Trouble.unavailable }
            heard += Int64(got)
        }
        // 标的时长是系统逐包数出来的，只差编码时开头结尾补的那一点
        guard Double(heard) / Double(rate) > seconds * 0.99 - 1 else { throw Trouble.incomplete }
        // 只在这个线程上问，看到的就是这个任务
        let count = neri_spatial_analysis_finish(core, { !Task.isCancelled })
        try Task.checkCancellation()
        guard count > 0 else { throw Trouble.silent }
        return Data(bytes: neri_spatial_analysis_data(core), count: Int(count))
    }
}
