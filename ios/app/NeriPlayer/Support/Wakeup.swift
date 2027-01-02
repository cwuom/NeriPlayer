import Foundation

/// 条件可能变了的时候叫一声，等着的再去看一眼。没有人叫时什么都不做，不用隔一会儿醒来看一次
final class Wakeup {
    private let strain: () -> Bool
    private let heat: () -> Bool
    private var waiting: [UUID: CheckedContinuation<Void, Never>] = [:]
    private var observers: [any NSObjectProtocol] = []

    init(strain: @escaping () -> Bool = { ProcessInfo.processInfo.isStrained }, heat: @escaping () -> Bool = { ProcessInfo.processInfo.isHot }) {
        (self.strain, self.heat) = (strain, heat)
        observers = [.NSProcessInfoPowerStateDidChange, ProcessInfo.thermalStateDidChangeNotification].map {
            NotificationCenter.default.addObserver(forName: $0, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.ring() }
            }
        }
    }

    isolated deinit { observers.forEach(NotificationCenter.default.removeObserver) }

    /// 低电量模式，或者机身发热：不是用户当场要的重活先等着
    var isStrained: Bool { strain() }
    /// 机身发热。正在放的歌要用的，省电时也做，这时才停
    var isHot: Bool { heat() }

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

    /// `prepare` 好了以后，省电或者发热时再等它过去，用户自己点的不用等。准备可能要很久，所以电量和温度放在后面看
    func untilCalm(isAsked: Bool, after prepare: () async throws -> Void = {}, onWait: () -> Void) async throws {
        try await prepare()
        while !isAsked, isStrained {
            onWait()
            try await until { !isStrained }
            // 等的时候可能换了网络，准备好的又用不了了
            try await prepare()
        }
    }
}

nonisolated extension ProcessInfo {
    var isStrained: Bool { isLowPowerModeEnabled || isHot }
    var isHot: Bool { thermalState.rawValue >= ThermalState.serious.rawValue }
}
