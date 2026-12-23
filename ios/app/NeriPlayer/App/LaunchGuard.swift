import Foundation

/// 连着两次刚打开就退出时，下一次先进安全模式，不加载其余部分
nonisolated enum LaunchGuard {
    private static let key = "launch.unfinished"
    private static let limit = 2

    /// 这次打开该不该走安全模式，打开时就定下来
    static let isSafeMode = shouldPause(after: UserDefaults.standard.integer(forKey: key))

    static func shouldPause(after unfinished: Int) -> Bool { unfinished >= limit }

    /// 应用一打开就记一笔，顺利用上了再划掉
    static func begin() {
        guard !isSafeMode else { return }
        UserDefaults.standard.set(UserDefaults.standard.integer(forKey: key) + 1, forKey: key)
        // 崩溃发生得很快，不能等系统自己存
        UserDefaults.standard.synchronize()
    }

    static func settled() { UserDefaults.standard.removeObject(forKey: key) }
}
