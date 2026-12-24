import Foundation
import NeriCore
import os

/// 模组给的歌曲和封面地址都从这里走，由核心逐跳核对能不能去。系统自己的网络栈看不到实际连到了哪台机器
nonisolated final class ModMediaProtocol: URLProtocol, @unchecked Sendable {
    /// 启动时设好一次，之后只读
    nonisolated(unsafe) private static var mods: Mods?

    private var running: ModMediaRequest?
    private var runLoop: CFRunLoop?
    /// 收得比用得快时停一停，整首歌不会堆在内存里
    private let room = DispatchSemaphore(value: 8)
    private let isStopped = OSAllocatedUnfairLock(initialState: false)

    @MainActor static func start(_ mods: Mods) { self.mods = mods }

    /// 后台下载由系统进程代劳，走不到这里，只能给前台的会话用
    static func prepare(_ configuration: URLSessionConfiguration) {
        configuration.protocolClasses = [ModMediaProtocol.self] + (configuration.protocolClasses ?? [])
    }

    static func handles(_ url: URL) -> Bool {
        // 模组包里自带的图片，不联网
        if url.host() == "mod-files.invalid" { return true }
        guard let fragment = url.fragment(percentEncoded: false) else { return false }
        return fragment.hasPrefix("neri-mod=") || fragment.hasPrefix("neri-mod-list=")
    }

    override class func canInit(with request: URLRequest) -> Bool { request.url.map(handles) ?? false }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        guard let mods = Self.mods, let url = request.url else {
            client?.urlProtocol(self, didFailWithError: URLError(.cannotConnectToHost))
            return
        }
        runLoop = CFRunLoopGetCurrent()
        running = mods.openMedia(url: url.absoluteString, headers: request.allHTTPHeaderFields ?? [:], reader: Reader(self))
    }

    override func stopLoading() {
        isStopped.withLock { $0 = true }
        running?.cancel()
        // 正等着位置的那次回调要放它走，不然那条线程一直占着
        room.signal()
    }

    /// 系统要求从发起请求的那个线程回话
    private func deliver(_ action: @escaping (any URLProtocolClient, ModMediaProtocol) -> Void) {
        guard let runLoop else { return }
        CFRunLoopPerformBlock(runLoop, CFRunLoopMode.defaultMode.rawValue) { [self] in
            if !isStopped.withLock(\.self), let client { action(client, self) }
        }
        CFRunLoopWakeUp(runLoop)
    }

    nonisolated private final class Reader: NSObject, ModMediaReader {
        private let owner: ModMediaProtocol
        init(_ owner: ModMediaProtocol) { self.owner = owner }

        func opened(status: Int32, headers: [String: String]) {
            owner.deliver { client, owner in
                guard let url = owner.request.url, let response = HTTPURLResponse(url: url, statusCode: Int(status), httpVersion: "HTTP/1.1", headerFields: headers) else { return }
                client.urlProtocol(owner, didReceive: response, cacheStoragePolicy: .notAllowed)
            }
        }

        func received(data: Data) {
            guard !owner.isStopped.withLock(\.self) else { return }
            owner.room.wait()
            owner.deliver { client, owner in
                client.urlProtocol(owner, didLoad: data)
                owner.room.signal()
            }
        }

        func finished(end: ModMediaEnd) {
            owner.deliver { client, owner in
                switch end {
                case .complete: client.urlProtocolDidFinishLoading(owner)
                case .timedOut: client.urlProtocol(owner, didFailWithError: URLError(.timedOut))
                default: client.urlProtocol(owner, didFailWithError: URLError(.networkConnectionLost))
                }
            }
        }
    }
}
