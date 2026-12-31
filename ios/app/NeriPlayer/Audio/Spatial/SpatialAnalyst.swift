import Foundation

/// 把一首歌从头分离一遍人声，边分离边算出空间摆法。只留几秒的声音在内存里，不落盘，算完就没有了
nonisolated final class SpatialAnalyst {
    enum Trouble: Error { case unavailable, incomplete }

    /// 从一个窗口里分出人声，两块内存都是双声道交错
    typealias Separate = @Sendable (_ music: UnsafePointer<Float>, _ vocals: UnsafeMutablePointer<Float>) throws -> Void

    /// 窗口之间只重叠百分之几，取各自中间那段接起来：这里只看人声在哪、有多响，不会真的放出来
    private static let overlap = 10

    private let window: Int
    private let lanes: [Separate]

    /// 两条线轮着来：一条等芯片算的时候，另一条由处理器解码、准备下一个窗口，芯片不用闲着
    convenience init(model: VoiceFinder.Model) throws {
        let first = try VoiceFinder(model.url, on: model.files.chip), second = try VoiceFinder(sharing: first)
        self.init(window: first.window, lanes: [first, second].map { finder in
            // 每条线只有一个线程在用
            nonisolated(unsafe) let finder = finder
            return { try finder.separate($0, into: $1) }
        })
    }

    /// 每条线在自己的线程上
    init(window: Int, lanes: [Separate]) { (self.window, self.lanes) = (window, lanes) }

    /// `seconds` 是标的时长，文件提前断掉的不要。每个窗口之前问一次 `check`，它出错就不算了。一点声音都没有时返回空
    func analyze(_ source: SongSource, seconds: Double, check: @escaping @Sendable () throws -> Void) throws -> SpatialStore.Result? {
        // 摆法按秒和赫兹记，和播放哪种音质、哪种采样率无关
        let rate = VoiceFinder.rate, decoder = try SongDecoder(source, rate: rate) { false }
        guard let core = neri_spatial_analysis_create(Double(rate)) else { throw Trouble.unavailable }
        defer { neri_spatial_analysis_destroy(core) }
        let line = AssemblyLine(decoder: decoder, core: core, window: window, edge: window * Self.overlap / 200, check: check)
        let lanes = lanes
        DispatchQueue.concurrentPerform(iterations: lanes.count) { line.work(lanes[$0]) }
        guard Double(try line.finish()) / Double(rate) > seconds * 0.9 else { throw Trouble.incomplete }
        var keeps = false
        let count = neri_spatial_analysis_finish(core, &keeps)
        guard count > 0 else { return nil }
        return keeps ? .map(Data(bytes: neri_spatial_analysis_data(core), count: Int(count))) : .keepsOriginal
    }
}

/// 几条线同时分离，读歌和交结果仍然按先后来
private nonisolated final class AssemblyLine: @unchecked Sendable {
    private struct Piece {
        var index: Int
        /// 取这一段接起来
        var middle: Range<Int>
    }

    private let decoder: SongDecoder
    private let core: OpaquePointer
    private let window: Int
    private let edge: Int
    private let check: @Sendable () throws -> Void

    private let reading = NSLock()
    // 下面几个由 reading 保护
    private var start: Int64 = 0
    private var taken = 0
    private var end = 0
    private var isOver = false

    private let turn = NSCondition()
    // 下面两个由 turn 保护
    private var given = 0
    private var trouble: (any Error)?

    init(decoder: SongDecoder, core: OpaquePointer, window: Int, edge: Int, check: @escaping @Sendable () throws -> Void) {
        (self.decoder, self.core, self.window, self.edge, self.check) = (decoder, core, window, edge, check)
    }

    func work(_ separate: SpatialAnalyst.Separate) {
        var music = [Float](repeating: 0, count: window * 2), vocals = music
        do {
            while let piece = try take(&music) {
                try autoreleasepool { try separate(music, &vocals) }
                guard give(piece, music, vocals) else { return }
            }
        } catch { stop(error) }
    }

    /// 全部做完以后返回这首歌有多少帧
    func finish() throws -> Int {
        if let trouble { throw trouble }
        return end
    }

    private func take(_ music: inout [Float]) throws -> Piece? {
        try reading.withLock {
            guard !isOver, turn.withLock({ trouble == nil }) else { return nil }
            try check()
            let valid = try autoreleasepool { try music.withUnsafeMutableBufferPointer { try decoder.read(from: start, count: window, into: $0.baseAddress!) } }
            isOver = valid < window
            guard valid > 0 else { return nil }
            // 第一个窗口的开头和最后一个窗口的结尾没有别的窗口来接
            let from = start == 0 ? 0 : edge, to = isOver ? valid : window - edge
            defer { (start, taken, end) = (start + Int64(window - 2 * edge), taken + 1, Int(start) + valid) }
            return Piece(index: taken, middle: from..<max(from, to))
        }
    }

    /// 轮到这个窗口才交。别的线出了错就返回假
    private func give(_ piece: Piece, _ music: [Float], _ vocals: [Float]) -> Bool {
        turn.withLock {
            while given != piece.index, trouble == nil { turn.wait() }
            guard trouble == nil else { return false }
            if !piece.middle.isEmpty {
                let from = 2 * piece.middle.lowerBound
                music.withUnsafeBufferPointer { music in
                    vocals.withUnsafeBufferPointer { neri_spatial_analysis_push(core, music.baseAddress! + from, $0.baseAddress! + from, Int32(piece.middle.count)) }
                }
            }
            given += 1
            turn.broadcast()
            return true
        }
    }

    private func stop(_ error: any Error) {
        turn.withLock {
            if trouble == nil { trouble = error }
            turn.broadcast()
        }
    }
}
