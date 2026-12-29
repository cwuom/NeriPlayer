import CoreML
import Foundation
import NeriCore
import os

/// 把歌从头到尾听一遍，记下每一刻像在唱哪个音。全程不出声，听完的内容留一会儿，换一份歌词不用重听
nonisolated final class SongListener: Sendable {
    enum Trouble: Error { case audio, network, model }

    private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "align")
    /// 这么久没人再用就把模型和听过的内容放掉
    private static let rest: DispatchTimeInterval = .seconds(120)

    fileprivate final class Room: @unchecked Sendable {
        // 只在 queue 上用
        var revision = ""
        var readings: ReadingTable?
        var networks: [HalfNetwork] = []
        var last: (song: String, heard: HeardAudio)?
        var visits = 0
    }

    private let queue = DispatchQueue(label: "moe.ouom.neriplayer.align", qos: .utility)
    private let room = Room()

    /// 查读音用的表
    func readings(_ files: LyricModelFiles) async throws -> ReadingTable {
        try await run { [room] _ in
            try room.open(files)
            guard let table = room.readings else { throw Trouble.model }
            return table
        }
    }

    /// `song` 是这份声音的名字，刚听过的同一份直接还给你
    func hear(_ source: SongSource, song: String, seconds: Double, files: LyricModelFiles, progress: @escaping @Sendable (Double) -> Void) async throws -> HeardAudio {
        try await run { [room] isCancelled in
            try room.open(files)
            if let last = room.last, last.song == song { return last.heard }
            room.last = nil
            let began = ContinuousClock.now
            let heard = try room.listen(to: source, seconds: seconds, files: files, isCancelled: isCancelled, progress: progress)
            room.last = (song, heard)
            Self.log.notice("listened to \(Int(seconds)) s in \(began.duration(to: .now).description, privacy: .public)")
            return heard
        }
    }

    /// 模型换了或删了
    func forget() { queue.async { [room] in room.clear() } }

    private func run<Value: Sendable>(_ work: @escaping @Sendable (@escaping @Sendable () -> Bool) throws -> Value) async throws -> Value {
        let cancelled = OSAllocatedUnfairLock(initialState: false)
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                queue.async { [room, queue] in
                    let check: @Sendable () -> Bool = { cancelled.withLock { $0 } }
                    let result = Result { () throws -> Value in
                        if check() { throw CancellationError() }
                        return try work(check)
                    }
                    room.visits += 1
                    let visit = room.visits
                    queue.asyncAfter(deadline: .now() + Self.rest) { if room.visits == visit { room.clear() } }
                    continuation.resume(with: result)
                }
            }
        } onCancel: { cancelled.withLock { $0 = true } }
    }
}

private nonisolated extension SongListener.Room {
    func clear() {
        networks = []
        readings = nil
        last = nil
        revision = ""
    }

    func open(_ files: LyricModelFiles) throws {
        guard revision != files.revision || readings == nil else { return }
        clear()
        readings = try ReadingTable(files.readings)
        revision = files.revision
    }

    func listen(to source: SongSource, seconds: Double, files: LyricModelFiles, isCancelled: @escaping @Sendable () -> Bool, progress: @Sendable (Double) -> Void) throws -> HeardAudio {
        let decoder: SongDecoder
        do { decoder = try SongDecoder(source, isInterrupted: isCancelled) } catch { throw Self.named(error) }
        guard let heard = HeardAudio(rate: decoder.rate) else { throw SongListener.Trouble.audio }
        // 解码占了大头，后面两个网络各听一遍很快
        let part = decoder.rate, share = 0.85
        var chunk = [Float](repeating: 0, count: part * 2), at: Int64 = 0
        while true {
            if isCancelled() { throw CancellationError() }
            // 读文件时的临时数据每次都放掉，不然要留到整首听完
            let count: Int
            do { count = try autoreleasepool { try decoder.read(from: at, count: part, into: &chunk) } } catch { throw Self.named(error) }
            if count > 0 { neri_heard_push(heard.pointer, chunk, Int32(count)) }
            at += Int64(count)
            progress(min(1, Double(at) / Double(part) / max(1, seconds)) * share)
            if count < part { break }
        }
        let windows = Int(neri_heard_finish(heard.pointer, Int32(LyricModelFiles.listeners)))
        // 提前断掉的文件对不出好结果
        guard windows > 0, Double(at) / Double(part) > seconds * 0.8 else { throw SongListener.Trouble.audio }
        for listener in 0..<LyricModelFiles.listeners {
            let network = try network(listener, files)
            for index in 0..<windows {
                if isCancelled() { throw CancellationError() }
                try autoreleasepool {
                    try network.run { input in
                        guard neri_heard_window(heard.pointer, Int32(index), input) else { throw SongListener.Trouble.model }
                    } take: { scores in
                        guard neri_heard_store(heard.pointer, Int32(listener), Int32(index), scores) else { throw SongListener.Trouble.model }
                    }
                }
                progress(share + (1 - share) * Double(listener * windows + index + 1) / Double(LyricModelFiles.listeners * windows))
            }
        }
        return heard
    }

    /// 很小的网络，只用处理器就比搬到别的芯片上还快，锁屏后也能算
    private func network(_ listener: Int, _ files: LyricModelFiles) throws -> HalfNetwork {
        while networks.count <= listener {
            networks.append(try HalfNetwork(
                files.network(networks.count), input: ("x", [1, 80, 2000]),
                output: ("scores", [1, Int(kNeriHeardFrames), Int(kNeriHeardColumns)]), units: .cpuOnly
            ))
        }
        return networks[listener]
    }

    private static func named(_ error: any Error) -> any Error {
        switch error {
        case SongDecoder.Trouble.interrupted: CancellationError()
        case SongDecoder.Trouble.unreachable: SongListener.Trouble.network
        default: SongListener.Trouble.audio
        }
    }
}

/// 听完的一首歌，可以拿去和任意一份歌词对齐
nonisolated final class HeardAudio: HeardSong, @unchecked Sendable {
    fileprivate let pointer: OpaquePointer

    fileprivate init?(rate: Int) {
        guard let made = neri_heard_create(Int32(rate)) else { return nil }
        pointer = made
    }

    deinit { neri_heard_destroy(pointer) }

    func time(plan: SyncLyricAlignPlan) -> HeardTimes? {
        let symbols = plan.symbols.values, unitEnds = plan.unitEnds.values, lineEnds = plan.lineEnds.values, starts = plan.lineStartMs.values
        let asides = plan.asides.values
        var times = [Int32](repeating: 0, count: unitEnds.count * 2)
        var confidence = [Float](repeating: 0, count: lineEnds.count), trusted = [UInt8](repeating: 0, count: lineEnds.count)
        var hasOffset = false, offset: Int32 = 0
        let isDone = symbols.withUnsafeBufferPointer { symbols in
            unitEnds.withUnsafeBufferPointer { unitEnds in
                lineEnds.withUnsafeBufferPointer { lineEnds in
                    asides.withUnsafeBufferPointer { asides in
                        starts.withUnsafeBufferPointer { starts in
                            guard let symbolBase = symbols.baseAddress, let unitBase = unitEnds.baseAddress, let lineBase = lineEnds.baseAddress, let asideBase = asides.baseAddress else { return false }
                            var lines = NeriSungLines(
                                symbols: symbolBase, symbolCount: Int32(symbols.count), unitEnds: unitBase, unitCount: Int32(unitEnds.count),
                                lineEnds: lineBase, asides: asideBase, lineCount: Int32(lineEnds.count), lineStarts: starts.baseAddress, lineStartCount: Int32(starts.count)
                            )
                            return neri_heard_align(pointer, &lines, &times, &confidence, &trusted, &hasOffset, &offset)
                        }
                    }
                }
            }
        }
        guard isDone else { return nil }
        return HeardTimes(times: .init(times), confidence: .init(confidence), trusted: .init(trusted), offsetMs: hasOffset ? KotlinInt(int: offset) : nil)
    }
}

/// 汉字、单词和假名各怎么读。文件映射到内存里，用到哪页读哪页
nonisolated final class ReadingTable: LyricReader, @unchecked Sendable {
    private let data: NSData
    private let pointer: OpaquePointer

    init(_ file: URL) throws {
        data = try NSData(contentsOf: file, options: .alwaysMapped)
        guard let made = neri_readings_open(data.bytes.assumingMemoryBound(to: UInt8.self), data.length) else { throw ModelRecipe.Trouble.damaged }
        pointer = made
    }

    deinit { neri_readings_close(pointer) }

    func pronounce(text: String, unitEnds: KotlinIntArray, language: Int32) -> KotlinIntArray? {
        let characters = Array(text.utf16), ends = unitEnds.values
        var out = [Int32](repeating: 0, count: 256 + characters.count * 8)
        var count = read(characters, ends, language, &out)
        if count < 0 {
            out = [Int32](repeating: 0, count: Int(-count))
            count = read(characters, ends, language, &out)
        }
        return count > 0 ? KotlinIntArray(Array(out[..<Int(count)])) : nil
    }

    private func read(_ text: [UInt16], _ ends: [Int32], _ language: Int32, _ out: inout [Int32]) -> Int32 {
        neri_readings_read(pointer, text, Int32(text.count), ends, Int32(ends.count), language, &out, Int32(out.count))
    }
}

// Kotlin 的数组只能一个一个地搬
private nonisolated extension KotlinIntArray {
    convenience init(_ values: [Int32]) {
        self.init(size: Int32(values.count))
        for (index, value) in values.enumerated() { set(index: Int32(index), value: value) }
    }

    var values: [Int32] { (0..<size).map { get(index: $0) } }
}

private nonisolated extension KotlinFloatArray {
    convenience init(_ values: [Float]) {
        self.init(size: Int32(values.count))
        for (index, value) in values.enumerated() { set(index: Int32(index), value: value) }
    }
}

private nonisolated extension KotlinBooleanArray {
    convenience init(_ values: [UInt8]) {
        self.init(size: Int32(values.count))
        for (index, value) in values.enumerated() { set(index: Int32(index), value: value != 0) }
    }

    var values: [UInt8] { (0..<size).map { get(index: $0) ? 1 : 0 } }
}
