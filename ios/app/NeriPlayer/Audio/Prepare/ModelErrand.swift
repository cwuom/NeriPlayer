import Foundation

/// 预处理要用模型时去要：正在下的等它一会儿，没下成的隔一阵再试。等不到就先做别的
@MainActor
final class ModelErrand {
    private let installer: any InstallableModel
    private let patience: Duration
    private let pause: Duration
    private let wakeup: Wakeup
    private let mayDownload: () -> Bool
    private var began: ContinuousClock.Instant?

    /// 下载途中网络变了也要问 `mayDownload`，不行了就停下。网络和下载的进展变了都会叫 `wakeup`
    init(_ installer: any InstallableModel, wakeup: Wakeup, patience: Duration = .seconds(20), pause: Duration = .seconds(300), mayDownload: @escaping () -> Bool) {
        (self.installer, self.wakeup, self.patience, self.pause, self.mayDownload) = (installer, wakeup, patience, pause, mayDownload)
    }

    /// 装好了返回真
    func run() async -> Bool {
        guard !installer.isInstalled else { return true }
        let now = ContinuousClock.now
        let since = if let began, began.duration(to: now) < pause { began } else { now }
        if since == now {
            // 网络不让下的不算试过，让下了马上就去
            guard installer.state.isBusy || mayDownload() else { return false }
            fetch()
        }
        began = since
        while installer.state.isBusy, since.duration(to: .now) < patience, (try? await Task.sleep(for: .milliseconds(200))) != nil {}
        return installer.isInstalled
    }

    /// 别处已经在下的不归这里管
    private func fetch() {
        guard !installer.state.isBusy else { return }
        installer.install()
        Task {
            while case .downloading = installer.state {
                guard mayDownload() else {
                    installer.cancel()
                    // 不是没下成，网络好了马上接着下
                    return began = nil
                }
                try? await wakeup.next()
            }
        }
    }
}
