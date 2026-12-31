import SwiftUI

/// 屏幕要不要一直亮着：有页面想让它亮，而且真的在放歌
final class ScreenAwake {
    private let grace: Duration
    private let isPlaying: () -> Bool
    private let apply: (Bool) -> Void
    private var pages: Set<UUID> = []
    private var isOn = false
    private var release: Task<Void, Never>?

    /// 换歌时会停一下，过了 `grace` 还没接着放才算停
    init(grace: Duration = .seconds(15), isPlaying: @escaping () -> Bool, apply: @escaping (Bool) -> Void = { UIApplication.shared.isIdleTimerDisabled = $0 }) {
        self.grace = grace
        self.isPlaying = isPlaying
        self.apply = apply
    }

    func set(_ page: UUID, _ isWanted: Bool) {
        if isWanted { pages.insert(page) } else { pages.remove(page) }
        update()
    }

    func update() {
        if pages.isEmpty || isPlaying() {
            release?.cancel()
            release = nil
            turn(on: !pages.isEmpty)
        } else if isOn, release == nil {
            release = Task { [weak self, grace] in
                try? await Task.sleep(for: grace)
                guard !Task.isCancelled else { return }
                self?.release = nil
                self?.turn(on: false)
            }
        }
    }

    private func turn(on: Bool) {
        guard isOn != on else { return }
        isOn = on
        apply(on)
    }
}

extension View {
    /// 这一页在的时候，放着歌就不让屏幕自己灭
    func keepsScreenAwake(_ isWanted: Bool) -> some View { modifier(KeepsScreenAwake(isWanted: isWanted)) }
}

private struct KeepsScreenAwake: ViewModifier {
    let isWanted: Bool
    @Environment(AppModel.self) private var app
    @State private var page = UUID()

    func body(content: Content) -> some View {
        content
            .onAppear { app.awake.set(page, isWanted) }
            .onChange(of: isWanted) { app.awake.set(page, isWanted) }
            .onDisappear { app.awake.set(page, false) }
    }
}
