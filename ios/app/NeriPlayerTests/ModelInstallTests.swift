import Foundation
import Synchronization
import Testing
@testable import NeriPlayer

/// 模型下载的结果要过一会儿才送到界面，取消以后才到的不能又把安装拉起来
@MainActor
@Suite(.serialized)
struct ModelInstallTests {
    /// 名字里带 slow 的一直不给，别的马上给完
    nonisolated private final class Files: URLProtocol {
        override class func canInit(with request: URLRequest) -> Bool { true }
        override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
        override func startLoading() {
            guard let url = request.url, !url.lastPathComponent.contains("slow"),
                  let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: ["Content-Length": "4"]) else { return }
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: Data(repeating: 1, count: 4))
            client?.urlProtocolDidFinishLoading(self)
        }
        override func stopLoading() {}
    }

    private func installer(_ names: [String]) -> (ModelInstaller<Int>, folder: URL) {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [Files.self]
        let folder = "test-model-\(UUID().uuidString)"
        let package = ModelInstaller<Int>.Package(
            folder: folder, address: URL(string: "https://models.invalid")!,
            files: names.map { .init(name: $0, size: 4, sha256: "") }, load: { _ in nil }, build: { _ in 7 }
        )
        return (ModelInstaller(package, transfer: ModelTransfer(configuration)), URL.applicationSupportDirectory.appending(path: folder))
    }

    /// 占住主线程，文件在后台收完，消息都排在后面等着
    private func holdMainThread(until file: URL) {
        for _ in 0..<200 where !FileManager.default.fileExists(atPath: file.path) { Thread.sleep(forTimeInterval: 0.01) }
        Thread.sleep(forTimeInterval: 0.1)
    }

    private func settle(_ installer: ModelInstaller<Int>) async throws {
        for _ in 0..<100 where !installer.isInstalled { try await Task.sleep(for: .milliseconds(20)) }
    }

    @Test(arguments: [["a.bin"], ["a.bin", "slow.bin"]])
    func aLateResultDoesNotUndoCancelling(_ names: [String]) async throws {
        let (installer, folder) = installer(names)
        installer.install()
        holdMainThread(until: folder.appending(path: "a.bin"))
        installer.cancel()
        try await Task.sleep(for: .milliseconds(300))
        #expect(installer.state == .none)
        #expect(!installer.isInstalled)
        installer.remove()
    }

    @Test func installingAgainRightAwayWorks() async throws {
        let (installer, _) = installer(["a.bin", "b.bin"])
        for _ in 0..<5 {
            installer.install()
            installer.cancel()
        }
        installer.install()
        try await settle(installer)
        #expect(installer.state == .ready && installer.model == 7)
        installer.remove()
    }

    /// 装的时候应用被关掉，下次启动不能自己又从头跑一遍，点了安装才接着装
    @Test(arguments: [false, true])
    func anInterruptedSetupWaitsForTheUser(wasInterrupted: Bool) async throws {
        let (installer, folder) = installer(["a.bin"])
        defer { installer.remove() }
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try Data(repeating: 1, count: 4).write(to: folder.appending(path: "a.bin"))
        let mark = folder.appending(path: "unfinished")
        if wasInterrupted { try Data().write(to: mark) }
        installer.resume()
        try await Task.sleep(for: .milliseconds(300))
        #expect(installer.isInstalled == !wasInterrupted)
        installer.install()
        try await settle(installer)
        #expect(installer.isInstalled)
        #expect(!FileManager.default.fileExists(atPath: mark.path))
    }
}
