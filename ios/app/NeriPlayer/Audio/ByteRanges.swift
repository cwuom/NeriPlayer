import Foundation

/// 已经落盘的字节区间，始终有序且互不相接
nonisolated struct ByteRanges: Codable, Equatable, Sendable {
    private(set) var spans: [Span] = []

    struct Span: Codable, Equatable, Sendable {
        var start: Int64
        var end: Int64
    }

    var totalBytes: Int64 { spans.reduce(0) { $0 + $1.end - $1.start } }

    mutating func insert(_ range: Range<Int64>) {
        guard !range.isEmpty else { return }
        // 顺序下载时绝大多数写入都接在某一段末尾，直接延长不用重建数组
        if let last = spans.last, range.lowerBound > last.end {
            spans.append(Span(start: range.lowerBound, end: range.upperBound))
            return
        }
        var merged = Span(start: range.lowerBound, end: range.upperBound)
        let first = spans.firstIndex { $0.end >= merged.start } ?? spans.count
        var after = first
        while after < spans.count, spans[after].start <= merged.end {
            merged.start = min(merged.start, spans[after].start)
            merged.end = max(merged.end, spans[after].end)
            after += 1
        }
        spans.replaceSubrange(first..<after, with: [merged])
    }

    mutating func remove(_ range: Range<Int64>) {
        spans = spans.flatMap { span in
            [Span(start: span.start, end: min(span.end, range.lowerBound)), Span(start: max(span.start, range.upperBound), end: span.end)].filter { $0.start < $0.end }
        }
    }

    /// 从 `offset` 起连续可读到哪里；没有数据时返回 `offset` 本身
    func contiguousEnd(from offset: Int64) -> Int64 {
        spans.first { $0.start <= offset && offset < $0.end }?.end ?? offset
    }

    /// `offset` 之后下一段已有数据的起点，下载缺口时到这里就可以停
    func nextStart(after offset: Int64) -> Int64? {
        spans.first { $0.start > offset }?.start
    }

    func covers(_ range: Range<Int64>) -> Bool {
        range.isEmpty || contiguousEnd(from: range.lowerBound) >= range.upperBound
    }
}
