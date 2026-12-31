import Foundation

/// 红心两边一对就改了云端，撤销导入也换不回来。导入和撤销的时候先不对，等“撤销”的提示过去再说
final class LikesHold {
    private let wait: Duration
    private let onStart: @MainActor () -> Void
    private let onEnd: @MainActor () async -> Void
    private var timer: Task<Void, Never>?
    private var works = 0
    /// 账号只换回来一半，不知道会对到谁那里，全换回来之前一直停着
    private var isStuck = false
    private var waiting: [CheckedContinuation<Void, Never>] = []

    init(wait: Duration = .seconds(10), onStart: @escaping @MainActor () -> Void = {}, onEnd: @escaping @MainActor () async -> Void) {
        self.wait = wait
        self.onStart = onStart
        self.onEnd = onEnd
    }

    var isOn: Bool { timer != nil || works > 0 || isStuck }

    /// 从现在算起再等一会儿
    func start() {
        if !isOn { onStart() }
        timer?.cancel()
        timer = Task {
            try? await Task.sleep(for: wait)
            guard !Task.isCancelled else { return }
            timer = nil
            if works == 0, !isStuck { await onEnd() }
        }
    }

    /// 换账号可能要等正在跑的同步，多久都等它做完，再从那时算起
    func during(_ work: () async throws -> Void) async rethrows {
        if !isOn { onStart() }
        works += 1
        defer {
            start()
            works -= 1
            if works == 0 {
                for item in waiting { item.resume() }
                waiting = []
            }
        }
        try await work()
    }

    /// 把账号换回去。没能全换回来就一直停着，再来一次做成了才放开
    func takeBack(_ rewind: () async throws -> Void) async throws {
        do { try await during(rewind) } catch {
            isStuck = true
            throw error
        }
        release()
    }

    /// 账号整个换好了，之前停在一半的不算了
    func release() { isStuck = false }

    /// 等正在换的账号换完
    func settled() async {
        while works > 0 { await withCheckedContinuation { waiting.append($0) } }
    }
}
