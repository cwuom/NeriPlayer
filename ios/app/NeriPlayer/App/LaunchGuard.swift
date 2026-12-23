import Foundation

/// 连着两次刚打开就退出时，下一次先进安全模式，不加载其余部分
nonisolated enum LaunchGuard {
    private static let key = "launch.unfinished"
    private static let limit = 2

    /// 这次打开该不该走安全模式，打开时就定下来
    static let isSafeMode = shouldPause(after: UserDefaults.standard.integer(forKey: key))

    /// 正停在安全模式里，根状态还没建。点了“恢复正常启动”后变回 false
    @MainActor private(set) static var isPaused = isSafeMode

    static func shouldPause(after unfinished: Int) -> Bool { unfinished >= limit }

    /// 应用一打开就记一笔，顺利用上了再划掉
    static func begin() {
        guard !isSafeMode else { return }
        add(1)
    }

    /// 根状态建好了。系统在后台拉起来的到这里为止，它随时会收走，不能算没打开成
    static func built() {
        guard !isSafeMode else { return }
        add(-1)
    }

    /// 窗口出来了，从这里起又算没用上，直到 [settled]
    @MainActor static func appeared() {
        guard !isSafeMode, !hasAppeared else { return }
        hasAppeared = true
        add(1)
    }

    /// 记的次数不动：接下来还是打不开的话，下次直接回到安全模式
    @MainActor static func resume() { isPaused = false }

    static func settled() { UserDefaults.standard.removeObject(forKey: key) }

    @MainActor private static var hasAppeared = false

    private static func add(_ change: Int) {
        UserDefaults.standard.set(max(0, UserDefaults.standard.integer(forKey: key) + change), forKey: key)
        // 崩溃发生得很快，不能等系统自己存
        UserDefaults.standard.synchronize()
    }
}
