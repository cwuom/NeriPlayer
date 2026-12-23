import Foundation

/// 在系统的后台会话里下载模型，锁屏、切走都不停，断了从断的地方接着。人声分离和逐字识别共用
nonisolated final class ModelTransfer: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    enum Event: Sendable {
        case progress(file: String, Int64)
        case finished
        case failed(isStorage: Bool)
    }

    static let shared = ModelTransfer()
    static let identifier = "moe.ouom.neriplayer.models"

    private var session: URLSession!
    private let lock = NSLock()
    /// 按文件夹名通知
    private var watchers: [String: @MainActor (Event) -> Void] = [:]
    private var reported: [Int: Int64] = [:]
    private var moved: Set<Int> = []
    private var hasDrained = false

    private override init() {
        super.init()
        let configuration = URLSessionConfiguration.background(withIdentifier: Self.identifier)
        configuration.sessionSendsLaunchEvents = true
        configuration.isDiscretionary = false
        configuration.proxyConfigurations = NetworkRoute.proxies
        NetworkRoute.prepare(configuration)
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        session = URLSession(configuration: configuration, delegate: self, delegateQueue: nil)
    }

    func watch(_ folder: URL, _ handler: @escaping @MainActor (Event) -> Void) { lock.withLock { watchers[folder.lastPathComponent] = handler } }

    /// `target` 要放在应用支持文件夹下的某个模型文件夹里
    func start(_ url: URL, to target: URL) {
        let leftover = Self.leftover(target)
        let task: URLSessionDownloadTask
        if let data = try? Data(contentsOf: leftover) {
            try? FileManager.default.removeItem(at: leftover)
            task = session.downloadTask(withResumeData: data)
        } else {
            task = session.downloadTask(with: url)
        }
        task.taskDescription = "\(target.deletingLastPathComponent().lastPathComponent)/\(target.lastPathComponent)"
        task.resume()
    }

    func cancel(in folder: URL) {
        session.getAllTasks { tasks in
            for case let task as URLSessionDownloadTask in tasks {
                guard let target = Self.target(task), target.deletingLastPathComponent().lastPathComponent == folder.lastPathComponent else { continue }
                task.cancel { data in try? data?.write(to: Self.leftover(target)) }
            }
        }
    }

    /// 这个文件夹里正在下的，各收了多少
    func running(in folder: URL) async -> [String: Int64] {
        var found: [String: Int64] = [:]
        for task in await session.allTasks where task.state == .running {
            guard let target = Self.target(task), target.deletingLastPathComponent().lastPathComponent == folder.lastPathComponent else { continue }
            found[target.lastPathComponent] = task.countOfBytesReceived
        }
        return found
    }

    /// 系统在后台把应用拉起来收结果，只给三十秒左右，等不到也要按时交代
    func drained() async {
        for _ in 0..<150 where !lock.withLock({ hasDrained }) { try? await Task.sleep(for: .milliseconds(100)) }
    }

    private static func leftover(_ target: URL) -> URL { target.appendingPathExtension("resume") }

    private static func target(_ task: URLSessionTask) -> URL? {
        guard let name = task.taskDescription, !name.contains("..") else { return nil }
        return URL.applicationSupportDirectory.appending(path: name)
    }

    private func send(_ event: Event, for task: URLSessionTask) {
        guard let folder = Self.target(task)?.deletingLastPathComponent().lastPathComponent, let handler = lock.withLock({ watchers[folder] }) else { return }
        DispatchQueue.main.async { handler(event) }
    }

    func urlSession(_ session: URLSession, downloadTask task: URLSessionDownloadTask, didWriteData written: Int64, totalBytesWritten total: Int64, totalBytesExpectedToWrite: Int64) {
        TrafficMeter.shared.add(written, .download)
        // 一秒几十次的回调没必要都送到界面
        let isWorth = lock.withLock {
            let last = reported[task.taskIdentifier] ?? 0
            guard total - last >= 512 << 10 || total < last else { return false }
            reported[task.taskIdentifier] = total
            return true
        }
        if isWorth, let target = Self.target(task) { send(.progress(file: target.lastPathComponent, total), for: task) }
    }

    func urlSession(_ session: URLSession, downloadTask task: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        guard let target = Self.target(task), (task.response as? HTTPURLResponse).map({ (200..<300).contains($0.statusCode) }) ?? true else { return }
        do {
            try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? FileManager.default.removeItem(at: target)
            try FileManager.default.moveItem(at: location, to: target)
            _ = lock.withLock { moved.insert(task.taskIdentifier) }
        } catch { send(.failed(isStorage: true), for: task) }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
        let hasMoved = lock.withLock {
            reported[task.taskIdentifier] = nil
            return moved.remove(task.taskIdentifier) != nil
        }
        if let error {
            let cocoa = error as NSError
            if let data = cocoa.userInfo[NSURLSessionDownloadTaskResumeData] as? Data, let target = Self.target(task) { try? data.write(to: Self.leftover(target)) }
            guard cocoa.code != NSURLErrorCancelled else { return }
            return send(.failed(isStorage: cocoa.code == NSURLErrorCannotWriteToFile || cocoa.code == NSURLErrorCannotCreateFile), for: task)
        }
        send(hasMoved ? .finished : .failed(isStorage: false), for: task)
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) { lock.withLock { hasDrained = true } }
}

nonisolated extension URL {
    /// 能重新下载的东西不占用户的备份空间
    func excludeFromBackup() throws {
        var place = self, values = URLResourceValues()
        values.isExcludedFromBackup = true
        try place.setResourceValues(values)
    }

    @concurrent
    func allocatedBytes() async -> Int64 {
        let files = FileManager.default.enumerator(at: self, includingPropertiesForKeys: [.totalFileAllocatedSizeKey])
        return (files?.allObjects as? [URL] ?? []).reduce(0) { $0 + Int64((try? $1.resourceValues(forKeys: [.totalFileAllocatedSizeKey]))?.totalFileAllocatedSize ?? 0) }
    }
}
