import Foundation
import Network
import Synchronization

/// 本机上的一个小服务器，按区间给数据。每个请求先等一会儿，像真的在网上
nonisolated final class RangeServer: Sendable {
    let requests = Mutex<[Range<Int>]>([])
    let sent = Mutex(0)
    private let body: Data
    private let type: String
    /// 每秒给多少字节，空的就是有多快给多快
    private let pace: Int?
    private let listener: NWListener
    private let queue = DispatchQueue(label: "test.server")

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

    private func serve(_ connection: NWConnection) {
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
        let range = from..<min(body.count, to + 1)
        requests.withLock { $0.append(range) }
        let head = "HTTP/1.1 206 Partial Content\r\nContent-Type: \(type)\r\nContent-Length: \(range.count)\r\nContent-Range: bytes \(from)-\(range.upperBound - 1)/\(body.count)\r\n\r\n"
        connection.send(content: Data(head.utf8), completion: .contentProcessed { [weak self] _ in self?.pour(connection, range) })
    }

    private func pour(_ connection: NWConnection, _ range: Range<Int>) {
        let part = range.prefix(pace.map { $0 / 20 } ?? range.count)
        guard !part.isEmpty else { return }
        connection.send(content: body[part], completion: .contentProcessed { [weak self] error in
            guard let self, error == nil else { return }
            sent.withLock { $0 += part.count }
            guard pace != nil else { return pour(connection, part.upperBound..<range.upperBound) }
            queue.asyncAfter(deadline: .now() + 0.05) { self.pour(connection, part.upperBound..<range.upperBound) }
        })
    }
}
