import NeriCore
import SwiftUI
import UIKit

/// 播放页上能由模组接手的三块地方
nonisolated enum TouchArea: String { case cover, lyrics, player }

/// 几块地方共用：封面、歌词和按键已经认下的手指，外面的播放页不再管
final class TouchClaims {
    fileprivate var claimed: Set<ObjectIdentifier> = []
}

extension EnvironmentValues {
    @Entry var touchClaims: TouchClaims?
}

extension View {
    /// 有模组要这里的手势时才挂上识别。`kinds` 之外的由界面自己认
    func modTouches(_ area: TouchArea, handledElsewhere: Set<String> = [], onDoubleTap: (() -> Void)? = nil) -> some View {
        modifier(ModTouches(area: area, elsewhere: handledElsewhere, onDoubleTap: onDoubleTap))
    }

    /// 这一块是应用自己的按键，落在上面的手指不算在播放页的手势里
    func claimsTouches() -> some View { modifier(ClaimsTouches()) }
}

private struct ModTouches: ViewModifier {
    let area: TouchArea
    let elsewhere: Set<String>
    let onDoubleTap: (() -> Void)?
    @Environment(AppModel.self) private var app
    @Environment(\.touchClaims) private var claims

    func body(content: Content) -> some View {
        let wish = app.mods.gestures[area.rawValue], wanted = (wish?.wanted ?? []).subtracting(elsewhere)
        content.gesture(
            TouchTrack(
                claims: claims, isOuter: area == .player, wanted: wanted, ownsTwoFingers: wish?.taken.contains { $0.hasPrefix("twoFinger") } == true
            ) { kind in
                if kind == TouchKind.doubleTap { onDoubleTap?() }
                _ = app.mods.core.gestures.perform(area: area.rawValue, kind: kind, direction: nil)
            },
            isEnabled: wish != nil || (area != .player && app.mods.gestures[TouchArea.player.rawValue] != nil)
        )
    }
}

private struct ClaimsTouches: ViewModifier {
    @Environment(AppModel.self) private var app
    @Environment(\.touchClaims) private var claims

    func body(content: Content) -> some View {
        content.gesture(TouchTrack(claims: claims, isOuter: false, wanted: [], ownsTwoFingers: false) { _ in }, isEnabled: app.mods.gestures[TouchArea.player.rawValue] != nil)
    }
}

/// 手势的名字，和模组清单里写的一样
nonisolated enum TouchKind {
    static let tap = "tap", doubleTap = "doubleTap", longPress = "longPress", drag = "drag", swipes: Set = ["swipeLeft", "swipeRight"]
}

private extension View {
    @ViewBuilder
    func gesture(_ track: TouchTrack, isEnabled: Bool) -> some View { if isEnabled { gesture(track) } else { self } }
}

private struct TouchTrack: UIGestureRecognizerRepresentable {
    let claims: TouchClaims?
    /// 最外面的那一层，别处认下的手指它不管
    let isOuter: Bool
    let wanted: Set<String>
    let ownsTwoFingers: Bool
    let found: (String) -> Void

    func makeUIGestureRecognizer(context: Context) -> TouchTrackRecognizer { TouchTrackRecognizer() }

    func updateUIGestureRecognizer(_ recognizer: TouchTrackRecognizer, context: Context) {
        recognizer.claims = claims
        recognizer.isOuter = isOuter
        recognizer.wanted = wanted
        recognizer.ownsTwoFingers = ownsTwoFingers
        recognizer.found = found
    }
}

/// 从手指落下到全部抬起，走了多远、算哪一种手势。规则和安卓一样，只记位移，不记在哪里。
/// 它在旁边看着，不挡应用自己的操作；只有模组接手了两根手指的手势时，才不让底下的列表跟着滚
final class TouchTrackRecognizer: UIGestureRecognizer {
    var claims: TouchClaims?
    var isOuter = false
    var wanted: Set<String> = []
    var ownsTwoFingers = false
    var found: (String) -> Void = { _ in }

    private var starts: [UITouch: CGPoint] = [:]
    private var down: Set<UITouch> = []
    private var begin: TimeInterval = 0
    private var moved = CGPoint.zero
    private var hasLeft = false
    /// 这一次不再算手势：手指太多，或者滑到一半又放下一根
    private var isSpoiled = false
    private var hold: Task<Void, Never>?
    private var lastTap: (at: TimeInterval, where: CGPoint)?

    init() {
        super.init(target: nil, action: nil)
        cancelsTouchesInView = false
        delaysTouchesEnded = false
    }

    override func canBePrevented(by other: UIGestureRecognizer) -> Bool { false }
    override func canPrevent(_ other: UIGestureRecognizer) -> Bool { ownsTwoFingers && starts.count == 2 && !(other is TouchTrackRecognizer) }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        if starts.isEmpty { begin = event.timestamp }
        if hasLeft { isSpoiled = true }
        down.formUnion(touches)
        for touch in touches { starts[touch] = place(touch) }
        // 第二根手指落下时重新量起，第一根之前的抖动不算
        for touch in down { starts[touch] = place(touch) }
        if !isOuter { claims?.claimed.formUnion(touches.map(ObjectIdentifier.init)) }
        hold?.cancel()
        if starts.count > 2 { isSpoiled = true }
        if starts.count == 1, wanted.contains(TouchKind.longPress) {
            hold = Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(500))
                if !Task.isCancelled { self?.held() }
            }
        } else if starts.count == 2, ownsTwoFingers, !isSpoiled, state == .possible {
            state = .began
        }
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) {
        // 先抬起一根以后，另一根怎么动都不算
        guard down.count == starts.count else { return }
        let moves = starts.map { touch, start in CGPoint(x: place(touch).x - start.x, y: place(touch).y - start.y) }
        moved = CGPoint(x: moves.map(\.x).reduce(0, +) / CGFloat(moves.count), y: moves.map(\.y).reduce(0, +) / CGFloat(moves.count))
        if !hasLeft, moves.contains(where: { hypot($0.x, $0.y) >= Self.slop }) {
            hasLeft = true
            hold?.cancel()
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) {
        down.subtract(touches)
        guard down.isEmpty else { return }
        hold?.cancel()
        if !isSpoiled, !(isOuter && isClaimed) { finish(event.timestamp) }
        state = state == .possible ? .failed : .ended
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) {
        down.subtract(touches)
        isSpoiled = true
        hold?.cancel()
        if down.isEmpty { state = state == .possible ? .failed : .cancelled }
    }

    override func reset() {
        super.reset()
        hold?.cancel()
        // 外面那一层看完了才忘掉，先后没有准，留到下一轮再清
        let ids = starts.keys.map(ObjectIdentifier.init), claims = claims, forgets = !isOuter
        if forgets { Task { claims?.claimed.subtract(ids) } }
        starts = [:]
        down = []
        moved = .zero
        hasLeft = false
        isSpoiled = false
    }

    private var isClaimed: Bool { claims.map { claims in starts.keys.contains { claims.claimed.contains(ObjectIdentifier($0)) } } ?? false }

    private func held() {
        guard down.count == 1, !hasLeft, !isSpoiled, !(isOuter && isClaimed) else { return }
        isSpoiled = true
        tell(TouchKind.longPress)
    }

    private func finish(_ now: TimeInterval) {
        let isHorizontal = abs(moved.x) > abs(moved.y), distance = isHorizontal ? abs(moved.x) : abs(moved.y)
        if starts.count == 2 {
            if !hasLeft { return now - begin < 0.3 ? tell("twoFingerTap") : () }
            guard distance >= 64 else { return }
            tell(isHorizontal ? (moved.x < 0 ? "twoFingerSwipeLeft" : "twoFingerSwipeRight") : (moved.y < 0 ? "twoFingerSwipeUp" : "twoFingerSwipeDown"))
        } else if hasLeft {
            if isHorizontal, distance >= Self.swipe { tell(moved.x < 0 ? "swipeLeft" : "swipeRight") }
        } else if now - begin < 0.5, let spot = starts.values.first {
            if let last = lastTap, begin - last.at < TouchTrackRecognizer.doubleTapGap, hypot(spot.x - last.where.x, spot.y - last.where.y) < 60 {
                lastTap = nil
                tell(TouchKind.doubleTap)
            } else {
                lastTap = (now, spot)
            }
        }
    }

    private func tell(_ kind: String) { if wanted.contains(kind) { found(kind) } }
    private func place(_ touch: UITouch) -> CGPoint { touch.location(in: nil) }

    static let doubleTapGap = 0.3
    private static let slop: CGFloat = 12
    private static let swipe: CGFloat = 56
}
