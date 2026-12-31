import Foundation
import Network
import Synchronization

/// 本机上的一个小服务器，按区间给数据。每个请求先等一会儿，像真的在网上
nonisolated final class RangeServer: Sendable {
    enum Manner {
        case ranges
        /// 不认区间，总是从头发整个文件
        case wholeFile
        /// 要中间的也发开头那一段，写明了发的是哪里
        case alwaysFirst
        /// 给的是中间一段，没写明一共有多长
        case unknownTotal
        /// 什么都不给
        case refuses
        /// 说给了那一段，其实什么都没给
        case sendsNothing
        /// 收下请求就再也不出声，连接也不断
        case silent
    }

    /// 开头那一段总是好好给，之后才照这个来
    let manner = Mutex(Manner.ranges)
    let requests = Mutex<[Range<Int>]>([])
    let sent = Mutex(0)
    /// 只给到这里，再往后先不给，请求一直开着。播放器会先看一眼结尾，那一小段照给
    let ceiling = Mutex(Int.max)
    /// 从这一段里开始要的都不给，别处照常
    let refused = Mutex<Range<Int>?>(nil)
    private let body: Data
    private let type: String
    /// 每秒给多少字节，空的就是有多快给多快
    private let pace: Int?
    private let listener: NWListener
    private let queue = DispatchQueue(label: "test.server")
    private let connections = Mutex<[NWConnection]>([])

    init(_ body: Data, type: String = "audio/wav", pace: Int? = nil) async throws {
        (self.body, self.type, self.pace) = (body, type, pace)
        listener = try NWListener(using: .tcp)
        listener.newConnectionHandler = { [weak self] in self?.serve($0) }
        await withCheckedContinuation { continuation in
            let once = Mutex(false)
            listener.stateUpdateHandler = { state in
                guard state == .ready, once.withLock({ let first = !$0; $0 = true; return first }) else { return }
                continuation.resume()
            }
            listener.start(queue: queue)
        }
    }

    deinit { listener.cancel() }

    var url: URL { URL(string: "http://127.0.0.1:\(listener.port!.rawValue)/song")! }

    /// 正在传的全部断开，像应用被系统挂起以后那样
    func dropConnections() { connections.withLock { open in open.forEach { $0.cancel() }; open = [] } }

    private func serve(_ connection: NWConnection) {
        connections.withLock { $0.append(connection) }
        connection.start(queue: queue)
        receive(connection, Data())
    }

    private func receive(_ connection: NWConnection, _ seen: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [weak self] data, _, isDone, error in
            guard let self, let data, !data.isEmpty, error == nil else { return connection.cancel() }
            let text = seen + data
            guard let end = text.firstRange(of: Data("\r\n\r\n".utf8)) else { return isDone ? connection.cancel() : receive(connection, text) }
            let head = String(decoding: text[..<end.lowerBound], as: UTF8.self)
            queue.asyncAfter(deadline: .now() + 0.05) { self.answer(connection, head) }
            receive(connection, Data(text[end.upperBound...]))
        }
    }

    private func answer(_ connection: NWConnection, _ head: String) {
        guard let match = head.firstMatch(of: /(?i)range: bytes=(\d+)-(\d+)/), let from = Int(match.1), let to = Int(match.2) else { return connection.cancel() }
        var range = from..<min(body.count, to + 1)
        requests.withLock { $0.append(range) }
        switch refused.withLock({ $0?.contains(from) }) == true ? .refuses : manner.withLock({ $0 }) {
        case .ranges, .unknownTotal: break
        case .silent: return
        case .refuses:
            return connection.send(content: Data("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".utf8), completion: .idempotent)
        case .wholeFile:
            let head = "HTTP/1.1 200 OK\r\nContent-Type: \(type)\r\nContent-Length: \(body.count)\r\n\r\n"
            return connection.send(content: Data(head.utf8), completion: .contentProcessed { [weak self, count = body.count] _ in self?.pour(connection, 0..<count) })
        case .sendsNothing:
            let head = "HTTP/1.1 206 Partial Content\r\nContent-Type: \(type)\r\nContent-Range: bytes \(range.lowerBound)-\(range.upperBound - 1)/\(body.count)\r\nContent-Length: 0\r\n\r\n"
            return connection.send(content: Data(head.utf8), completion: .idempotent)
        case .alwaysFirst: range = 0..<range.count
        }
        let total = manner.withLock { $0 == .unknownTotal } ? "*" : "\(body.count)"
        let head = "HTTP/1.1 206 Partial Content\r\nContent-Type: \(type)\r\nContent-Length: \(range.count)\r\nContent-Range: bytes \(range.lowerBound)-\(range.upperBound - 1)/\(total)\r\n\r\n"
        connection.send(content: Data(head.utf8), completion: .contentProcessed { [weak self, range] _ in self?.pour(connection, range) })
    }

    private func pour(_ connection: NWConnection, _ range: Range<Int>) {
        // 传到一半没了声音
        if manner.withLock({ $0 == .silent }) { return }
        let ceiling = ceiling.withLock { range.lowerBound < body.count - 1 << 20 ? $0 : .max }
        if range.lowerBound >= ceiling, !range.isEmpty { return queue.asyncAfter(deadline: .now() + 0.05) { [weak self] in self?.pour(connection, range) } }
        let part = range.prefix(min(pace.map { $0 / 20 } ?? range.count, ceiling - range.lowerBound))
        guard !part.isEmpty else { return }
        connection.send(content: body[part], completion: .contentProcessed { [weak self] error in
            guard let self, error == nil else { return }
            sent.withLock { $0 += part.count }
            guard pace != nil || ceiling < range.upperBound else { return pour(connection, part.upperBound..<range.upperBound) }
            queue.asyncAfter(deadline: .now() + 0.05) { self.pour(connection, part.upperBound..<range.upperBound) }
        })
    }
}
