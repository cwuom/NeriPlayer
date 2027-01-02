import os

/// 空间音频的个人设置，界面改、音频线程读。拿不到锁就下次再来，绝不等待
nonisolated final class SpatialKnobs: Sendable {
    private let state = OSAllocatedUnfairLock(initialState: (taste: SpatialTaste(), version: 1))

    func set(_ taste: SpatialTaste) {
        state.withLock { state in
            guard state.taste != taste else { return }
            state = (taste, state.version + 1)
        }
    }

    var taste: SpatialTaste { state.withLock { $0.taste } }

    /// 上次看过以后没有改过的话是空的
    func read(after seen: Int) -> (taste: NeriSpatialTaste, version: Int)? {
        guard let now = state.withLockIfAvailable({ $0 }), now.version != seen else { return nil }
        return (now.taste.native, now.version)
    }
}
