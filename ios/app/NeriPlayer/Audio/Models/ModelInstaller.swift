import Observation
import OSLog
import UIKit

/// 一个能下载安装的模型缺什么、错在哪
nonisolated enum ModelInstallFailure: Equatable { case network, damaged, storage, tooSlow, setup }

nonisolated enum ModelInstallState: Equatable {
    case none
    case downloading(received: Int64, total: Int64)
    /// 核对、拼模型，让芯片认识它。人声分离第一次要一两分钟
    case preparing
    case ready
    case failed(ModelInstallFailure)

    var isBusy: Bool { if case .downloading = self { true } else { self == .preparing } }
}

/// 界面只关心这些，不管装的是哪一种
protocol InstallableModel: AnyObject {
    var state: ModelInstallState { get }
    var isInstalled: Bool { get }
    /// 要下载多少。应用里的说明书读不出来时是 0
    var downloadBytes: Int64 { get }
    /// 装好以后占多少
    var bytes: Int64 { get }
    /// 文件都下好了，只差装上
    var isDownloaded: Bool { get }
    func install()
    func cancel()
    func remove()
}

/// 下载公开的模型文件，在本机核对、拼好、装上。没下完的下次接着下
@Observable
final class ModelInstaller<Model: Sendable>: InstallableModel {
    struct Package {
        /// 应用支持文件夹里的名字
        var folder: String
        /// 发布页地址，文件名接在后面
        var address: URL
        var files: [ModelRecipe.Source]
        /// 要编译的在后台没有时间做，测出来的速度也不准，等回到前台再装
        var needsForeground = true
        /// 已经装好的直接读出来
        var load: (URL) -> Model?
        /// 核对下载的文件并装到文件夹里
        var build: @concurrent @Sendable (URL) async throws -> Model
    }

    private(set) var state = ModelInstallState.none { didSet { if state != oldValue { onChange?() } } }
    private(set) var model: Model?
    private(set) var bytes: Int64 = 0
    let downloadBytes: Int64
    var isInstalled: Bool { model != nil }
    @ObservationIgnored var onChange: (() -> Void)?

    @ObservationIgnored private let folder: URL
    @ObservationIgnored private let package: Package
    @ObservationIgnored private let transfer: ModelTransfer
    @ObservationIgnored private var received: [String: Int64] = [:]
    @ObservationIgnored private var work: Task<Void, Never>?
    @ObservationIgnored private var round = 0

    init(_ package: Package, transfer: ModelTransfer = .shared) {
        self.package = package
        self.transfer = transfer
        folder = URL.applicationSupportDirectory.appending(path: package.folder, directoryHint: .isDirectory)
        downloadBytes = package.files.reduce(0) { $0 + Int64($1.size) }
        transfer.watch(folder) { [weak self] event in self?.received(event) }
        if let saved = package.load(folder) {
            model = saved
            state = .ready
            measure()
        }
    }

    private func place(_ file: ModelRecipe.Source) -> URL { folder.appending(path: file.name) }
    /// 正在装，或者没装成、下载的还留着的时候才有这个文件
    private var unfinished: URL { folder.appending(path: "unfinished") }
    var isDownloaded: Bool { !package.files.isEmpty && missing.isEmpty }
    private var missing: [ModelRecipe.Source] { package.files.filter { !FileManager.default.fileExists(atPath: place($0).path) } }

    /// 上次没下完或没拼完的，接着来
    func resume() {
        guard model == nil, !package.files.isEmpty, FileManager.default.fileExists(atPath: folder.path) else { return }
        // 上次装到一半应用就没了，或者没装成。人声分离要让手机满负荷跑好几分钟，不能每次打开都重来一遍，等用户自己点
        if missing.isEmpty { return FileManager.default.fileExists(atPath: unfinished.path) ? () : assemble() }
        Task {
            let running = await transfer.running(in: folder)
            guard !running.isEmpty, state == .none else { return }
            countFinished()
            received.merge(running) { $1 }
            showProgress()
        }
    }

    func install() {
        guard !state.isBusy, model == nil, !package.files.isEmpty else { return }
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try folder.excludeFromBackup()
        } catch { return state = .failed(.storage) }
        let missing = missing
        if missing.isEmpty { return assemble() }
        // 下载的文件、拼的过程和编译结果同时在，要三份的地方
        let free = (try? folder.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage ?? .max
        guard free > downloadBytes * 3 else { return state = .failed(.storage) }
        received = [:]
        countFinished()
        showProgress()
        transfer.begin(in: folder)
        for file in missing { transfer.start(package.address.appending(path: file.name), to: place(file)) }
    }

    func cancel() {
        transfer.cancel(in: folder)
        work?.cancel()
        if state.isBusy { state = .none }
    }

    func remove() {
        cancel()
        model = nil
        bytes = 0
        state = .none
        // 先挪走再慢慢删，马上又点下载也不会删到新的
        let old = URL.temporaryDirectory.appending(path: "old-model-\(UUID().uuidString)")
        do { try FileManager.default.moveItem(at: folder, to: old) } catch { return }
        Task.detached(priority: .utility) { try? FileManager.default.removeItem(at: old) }
    }

    private func countFinished() {
        let missing = Set(missing.map(\.name))
        for file in package.files where !missing.contains(file.name) { received[file.name] = Int64(file.size) }
    }

    private func showProgress() { state = .downloading(received: received.values.reduce(0, +), total: downloadBytes) }

    private func received(_ event: ModelTransfer.Event) {
        guard model == nil, state != .preparing else { return }
        switch event {
        case .progress(let file, let count):
            // 刚启动、还没数清已经下好多少时先不显示
            guard case .downloading = state else { return }
            received[file] = count
            showProgress()
        case .finished: if missing.isEmpty { assemble() } else { countFinished(); showProgress() }
        case .failed(let isStorage):
            transfer.cancel(in: folder)
            state = .failed(isStorage ? .storage : .network)
        }
    }

    private func assemble() {
        guard state != .preparing else { return }
        state = .preparing
        let build = package.build, load = package.load, needsForeground = package.needsForeground, folder = folder, unfinished = unfinished, before = work
        round += 1
        let turn = round
        work = Task {
            defer { if turn == round { work = nil } }
            // 编译停不下来。取消后又点了下载，要等上一次收场，它要是装好了就直接用
            await before?.value
            guard !Task.isCancelled else { return }
            // 等的时候不能占着后台时间，占到头应用会被系统结束
            if needsForeground, UIApplication.shared.applicationState == .background {
                for await _ in NotificationCenter.default.notifications(named: UIApplication.didBecomeActiveNotification).map({ _ in true }) { break }
            }
            guard !Task.isCancelled else { return }
            let pass = BackgroundPass("prepare-model")
            defer { pass.end() }
            do {
                let made: Model
                if let known = load(folder) { made = known } else {
                    try Data().write(to: unfinished)
                    made = try await build(folder)
                    try? FileManager.default.removeItem(at: unfinished)
                }
                guard !Task.isCancelled else { return }
                package.files.forEach { try? FileManager.default.removeItem(at: place($0)) }
                model = made
                state = .ready
                measure()
            } catch {
                guard !Task.isCancelled else {
                    try? FileManager.default.removeItem(at: unfinished)
                    return
                }
                AppLog.app.error("model setup failed: \(errorTrail(error), privacy: .public)")
                let trouble = error as? ModelRecipe.Trouble
                // 太慢不是文件的错，留着也没用；坏了的更不能留
                if trouble == .tooSlow || trouble == .damaged { (package.files.map(place) + [unfinished]).forEach { try? FileManager.default.removeItem(at: $0) } }
                switch trouble {
                case .tooSlow: state = .failed(.tooSlow)
                case .damaged: state = .failed(.damaged)
                case .noRoom: state = .failed(.storage)
                case nil: state = .failed(error is CocoaError || error is POSIXError ? .storage : .setup)
                }
            }
        }
    }

    private func measure() {
        let folder = folder
        Task { bytes = await folder.allocatedBytes() }
    }
}
