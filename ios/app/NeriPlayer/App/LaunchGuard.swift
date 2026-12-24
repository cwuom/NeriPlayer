import Foundation

/// 连着两次刚打开就退出时，下一次先进安全模式，不加载其余部分
nonisolated enum LaunchGuard {
    private static let tally = LaunchTally(store: .standard)

    /// 这次打开该不该走安全模式，打开时就定下来
    static var isSafeMode: Bool { tally.isSafeMode }

    /// 正停在安全模式里，根状态还没建。点了“恢复正常启动”后变回 false
    @MainActor private(set) static var isPaused = isSafeMode
    @MainActor private static var hasAppeared = false

    static func begin() { tally.begin() }
    static func built() { tally.built() }
    static func settled() { tally.settled() }

    /// 窗口出来了，从这里起又算没用上，直到 [settled]
    @MainActor static func appeared() {
        guard !hasAppeared else { return }
        hasAppeared = true
        tally.begin()
    }

    /// 记的次数不动：接下来还是打不开的话，下次直接回到安全模式
    @MainActor static func resume() { isPaused = false }
}

/// 有几次打开以后没用上。`UserDefaults` 在哪个线程都能用，只是没有标出来
nonisolated struct LaunchTally: @unchecked Sendable {
    private static let key = "launch.unfinished"
    private static let limit = 2

    let isSafeMode: Bool
    private let store: UserDefaults

    init(store: UserDefaults) {
        self.store = store
        isSafeMode = store.integer(forKey: Self.key) >= Self.limit
    }

    /// 一打开就记一笔，顺利用上了再划掉
    func begin() { add(1) }

    /// 根状态建好了。系统在后台拉起来的到这里为止，它随时会收走，不能算没打开成
    func built() { add(-1) }

    func settled() { store.removeObject(forKey: Self.key) }

    /// 安全模式里不再记，次数留到用上为止
    private func add(_ change: Int) {
        guard !isSafeMode else { return }
        store.set(max(0, store.integer(forKey: Self.key) + change), forKey: Self.key)
        // 崩溃发生得很快，不能等系统自己存
        store.synchronize()
    }
}
