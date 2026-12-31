import Foundation

/// 条件可能变了的时候叫一声，等着的再去看一眼。没有人叫时什么都不做，不用隔一会儿醒来看一次
final class Wakeup {
    private let strain: () -> Bool
    private var waiting: [UUID: CheckedContinuation<Void, Never>] = [:]
    private var observers: [any NSObjectProtocol] = []

    init(strain: @escaping () -> Bool = { ProcessInfo.processInfo.isStrained }) {
        self.strain = strain
        observers = [.NSProcessInfoPowerStateDidChange, ProcessInfo.thermalStateDidChangeNotification].map {
            NotificationCenter.default.addObserver(forName: $0, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.ring() }
            }
        }
    }

    isolated deinit { observers.forEach(NotificationCenter.default.removeObserver) }

    /// 低电量模式，或者机身发热：不是用户当场要的重活先等着
    var isStrained: Bool { strain() }

    func ring() {
        let found = waiting.values
        waiting = [:]
        found.forEach { $0.resume() }
    }

    /// 等到下一次叫，取消时马上返回
    func next() async throws {
        let id = UUID()
        await withTaskCancellationHandler {
            await withCheckedContinuation { if Task.isCancelled { $0.resume() } else { waiting[id] = $0 } }
        } onCancel: {
            Task { @MainActor in waiting.removeValue(forKey: id)?.resume() }
        }
        try Task.checkCancellation()
    }

    func until(_ isMet: () -> Bool) async throws {
        while !isMet() { try await next() }
    }

    /// 省电或者发热时等它过去。用户自己点的马上做
    func untilCalm(isAsked: Bool, onWait: () -> Void) async throws {
        guard !isAsked, isStrained else { return }
        onWait()
        try await until { !isStrained }
    }
}

nonisolated extension ProcessInfo {
    var isStrained: Bool { isLowPowerModeEnabled || thermalState.rawValue >= ThermalState.serious.rawValue }
}
