import NeriCore
import Observation
import SwiftUI

/// 一排封面，正在放的那张停在中间，前后几首在两边。
///
/// 每张封面有一个固定的序号，`scroll` 是现在看着第几张，手指和弹簧只改这一个数。
/// 换歌以后，正在放的那张换到新的序号上，画面上什么都没有动，所以歌什么时候真的换过来都接得上
@Observable
final class CoverDeck {
    struct Card: Identifiable {
        let id: Int
        let song: Song?
    }

    var scroll = 0.0
    private(set) var song: Song?
    private(set) var base = 0
    private(set) var isMoving = false
    /// 中间这张是滑过来的，已经在原位，再淡一次反而会闪
    private(set) var hasTurned = false
    private var near: [Int: Song] = [:]

    /// 画面上现在看着第几张，动画进行到一半时按住封面要从这里接着走
    @ObservationIgnored var shown = 0.0
    @ObservationIgnored var style: ModCoverStyle?
    /// 松手以后去换歌，真的换过来时会走到 `place`
    @ObservationIgnored var step: (Bool) -> Void = { _ in }
    /// 能不能换到前后那一首
    @ObservationIgnored var canStep: (Bool) -> Bool = { _ in false }
    @ObservationIgnored private(set) var isHeld = false
    @ObservationIgnored private(set) var target = 0
    @ObservationIgnored private var origin = 0.0
    @ObservationIgnored private var start = 0.0
    @ObservationIgnored private var pulled = 0.0
    /// 手里拖着的时候别的地方换了歌，松手时不能再拿它去换一首
    @ObservationIgnored private var isOutdated = false
    @ObservationIgnored private var flight = 0
    @ObservationIgnored private var patience: Task<Void, Never>?

    /// 停着的时候只画中间这一张
    func cards(or song: Song?) -> [Card] {
        guard isMoving else { return [Card(id: base, song: self.song ?? song)] }
        return (-2...2).compactMap { distance in distance == 0 ? Card(id: base, song: self.song) : near[distance].map { Card(id: base + distance, song: $0) } }
    }

    /// 同一首歌来几次都一样，换了歌才会挪。`near` 是隔着几首的是哪一首
    func place(_ next: Song?, near: [Int: Song]) {
        if next?.key != song?.key {
            hasTurned = false
            if song != nil, let next { turn(to: next.key) }
            song = next
        } else if next?.coverUrl != song?.coverUrl {
            // 还是这一首，只是换了封面
            hasTurned = false
            song = next
        }
        self.near = near
        if !isHeld, scroll != Double(target) { fly() }
    }

    private func turn(to key: String) {
        let waited = target - base
        // 先看松手时去的方向，两边是同一首歌时才不会认错
        let distance = [waited, waited.signum(), 1, -1, 2, -2].first { $0 != 0 && near[$0]?.key == key }
        if waited != 0 {
            let went = distance ?? waited
            base += went
            hasTurned = true
            // 换到了别的方向，或者一下子换过了头，不用再等原来那首
            if (target - base).signum() == -waited.signum() || went.signum() != waited.signum() { giveUpWaiting() }
        } else if isHeld {
            isOutdated = true
            // 换过来的正是手里拖出来的那张，松手以后它接着滑到中间
            guard let distance, distance.signum() == (pulled > 0 ? 1 : pulled < 0 ? -1 : 0) else { return }
            base += distance.signum()
            target = base
            hasTurned = true
        } else if style?.always == true {
            base += distance ?? 1
            target = base
            hasTurned = true
        }
    }

    /// 停回正在放的那张。手里还拖着的是照原来那一排算的，松手也不算数了
    private func giveUpWaiting() {
        target = base
        isOutdated = isHeld
    }

    func grab(at x: CGFloat) {
        flight += 1
        isHeld = true
        isOutdated = false
        isMoving = true
        origin = x
        start = shown
        pulled = 0
        still { scroll = start }
    }

    /// 往左拖是下一首
    func pull(to x: CGFloat, width: CGFloat) {
        pulled = -(x - origin) / (width * span)
        let wanted = start + pulled
        // 一次最多拖一张，没有歌的那一边拖不动多远
        let low = canStep(false) ? target - 1 : min(base, target), high = canStep(true) ? target + 1 : max(base, target)
        let inside = min(Double(high), max(Double(low), wanted))
        still { scroll = inside + (wanted - inside) * Self.rubber }
    }

    /// 拖起来以后又往下拉走了，是想收起播放页，不是想换歌
    func end(moved: CGSize, velocity: CGFloat, width: CGFloat) {
        if abs(moved.width) > abs(moved.height) { release(velocity: velocity, width: width) } else { cancel() }
    }

    /// `velocity` 是每秒走多少点
    func release(velocity: CGFloat, width: CGFloat) {
        isHeld = false
        let isForward = pulled > 0, isFling = abs(velocity) >= Self.fling
        let isThrown = isFling && (velocity < 0) == isForward
        // 往回甩是反悔了
        let isRegretted = isFling && !isThrown
        if pulled != 0, !isOutdated, !isRegretted, abs(pulled) * span >= Self.commit || isThrown, canStep(isForward) {
            target += isForward ? 1 : -1
            step(isForward)
            awaitSong()
        }
        // 甩得再快也不超过这么多张，不然会冲过头露出再下一首
        fly(min(Self.maxSpeed, max(-Self.maxSpeed, -velocity / (width * span))))
    }

    /// 手势被系统或别的控件收走了，不管拖了多远都不算数
    func cancel() {
        isHeld = false
        fly()
    }

    private var span: Double { style?.span ?? 1 }

    /// 一起听时可能不让换，模组也可能不想换
    private func awaitSong() {
        patience?.cancel()
        patience = Task {
            try? await Task.sleep(for: .seconds(1.5))
            guard !Task.isCancelled, target != base else { return }
            giveUpWaiting()
            if !isHeld { fly() }
        }
    }

    private func fly(_ speed: Double = 0) {
        flight += 1
        isMoving = true
        let now = flight, goal = Double(target), distance = goal - scroll
        let stiffness = style?.stiffness ?? 220, damping = 2 * (style?.damping ?? 0.88) * stiffness.squareRoot()
        let spring = Animation.interpolatingSpring(mass: 1, stiffness: stiffness, damping: damping, initialVelocity: abs(distance) > 0.001 ? speed / distance : 0)
        withAnimation(UIAccessibility.isReduceMotionEnabled ? nil : spring) { scroll = goal } completion: { [weak self] in
            guard let self, flight == now else { return }
            isMoving = false
        }
    }

    private func still(_ change: () -> Void) {
        var transaction = Transaction()
        transaction.disablesAnimations = true
        withTransaction(transaction, change)
    }

    /// 叠在一起时谁在上面，数大的在上面
    func height(_ index: Int) -> Double {
        switch style?.front {
        case .previous: Double(-index)
        case .next: Double(index)
        default: index == Int(shown.rounded()) ? 1 : 0
        }
    }

    /// 拖过封面宽度的这么多就算数
    private static let commit = 0.28
    private static let fling: CGFloat = 800
    /// 前后没有歌时拖不动多远
    private static let rubber = 0.25
    private static let maxSpeed = 9.0
}

/// 排在第 `index` 张的封面，按现在的位置摆好。模组能换掉摆法，没有换时就是左右排开
private struct CoverPose: ViewModifier, Animatable {
    let index: Int
    var scroll: Double
    let size: CGFloat
    let deck: CoverDeck

    nonisolated var animatableData: Double {
        get { scroll }
        set { scroll = newValue }
    }

    @ViewBuilder
    func body(content: Content) -> some View {
        let _ = deck.shown = scroll
        let at = Double(index) - scroll
        if let place = deck.style?.place(at: at) {
            let anchor = UnitPoint(x: place.anchorX, y: place.anchorY)
            content
                .scaleEffect(place.scale, anchor: anchor)
                .rotation3DEffect(.degrees(place.rotateX), axis: (1, 0, 0), anchor: anchor, perspective: size / Self.eye)
                .rotation3DEffect(.degrees(place.rotateY), axis: (0, 1, 0), anchor: anchor, perspective: size / Self.eye)
                .rotationEffect(.degrees(place.rotate), anchor: anchor)
                .offset(x: place.x * size, y: place.y * size)
                .opacity(place.alpha)
                .zIndex(deck.height(index))
        } else {
            content.offset(x: at * (size + 28))
        }
    }

    /// 眼睛离封面多远，和安卓一样
    private static let eye: CGFloat = 2240
}

/// 可以左右滑动切歌的封面，滑动时旁边能看到上一首和下一首
struct CoverPager: View {
    let size: CGFloat
    let open: () -> Void
    /// 长按看大图，能放大，也能存到相册
    let zoom: () -> Void
    /// 两边还有多宽是自己的，再往外就是歌词了。空的不限
    let overhang: CGFloat?

    init(size: CGFloat, overhang: CGFloat? = nil, open: @escaping () -> Void, zoom: @escaping () -> Void) {
        self.size = size
        self.open = open
        self.zoom = zoom
        self.overhang = overhang
    }

    @Environment(AppModel.self) private var app
    @State private var deck = CoverDeck()
    @GestureState private var isTouching = false

    var body: some View {
        let near = near, order = [-2, -1, 0, 1, 2].map { $0 == 0 ? app.player.song : near[$0] }.map { [$0?.key, $0?.coverUrl] }
        let wish = app.mods.gestures[TouchArea.cover.rawValue], takesSwipes = wish.map { !$0.taken.isDisjoint(with: TouchKind.swipes) } ?? false
        let takesDrag = wish?.taken.contains(TouchKind.drag) == true, waits = wish?.wanted.contains(TouchKind.doubleTap) == true
        ZStack {
            ForEach(deck.cards(or: app.player.song)) { card in
                ArtworkView(size: size, song: card.song, isCurrent: card.id == deck.base, fades: !deck.hasTurned)
                    .modifier(CoverPose(index: card.id, scroll: deck.scroll, size: size, deck: deck))
            }
        }
        .frame(width: size, height: size)
        .modifier(CoverWindow(isOn: size < 140))
        .contentShape(.rect)
        .modifier(CoverTaps(waits: waits) { act(TouchKind.tap, open) } double: { act(TouchKind.doubleTap, open) })
        .onLongPressGesture(minimumDuration: 0.45) { act(TouchKind.longPress, zoom) }
        .gesture(swipe, isEnabled: takesDrag || !takesSwipes)
        .modTouches(.cover, handledElsewhere: [TouchKind.tap, TouchKind.doubleTap, TouchKind.longPress, TouchKind.drag])
        .onChange(of: app.mods.scene.coverMotion, initial: true) { deck.style = app.mods.scene.coverMotion }
        .onChange(of: order, initial: true) { deck.place(app.player.song, near: near) }
        .task(id: app.player.song?.key) { await preload() }
        .onChange(of: isTouching) { _, touching in
            // 手势被系统打断时没有结束回调，封面不能停在半路
            if !touching, deck.isHeld { deck.cancel() }
        }
        .onAppear {
            deck.canStep = { [app] forward in app.player.controller.canStep && app.player.controller.songBeside(distance: forward ? 1 : -1) != nil }
            deck.step = { [app] forward in
                if app.mods.core.gestures.perform(area: TouchArea.cover.rawValue, kind: TouchKind.drag, direction: forward ? "next" : "previous") { return }
                app.core.player.slide(distance: forward ? 1 : -1)
            }
        }
        .modifier(CoverMargin(width: overhang))
    }

    /// 前后各两首，队列或者要跳过的歌一变就重新看
    private var near: [Int: Song] {
        _ = app.player.filterChanges
        guard app.player.queue.indices.contains(app.player.queueIndex) else { return [:] }
        return [-2, -1, 1, 2].reduce(into: [:]) { $0[$1] = app.player.controller.songBeside(distance: Int32($1)) }
    }

    private func act(_ kind: String, _ own: () -> Void) { if !app.mods.core.gestures.perform(area: TouchArea.cover.rawValue, kind: kind, direction: nil) { own() } }

    private var swipe: some Gesture {
        DragGesture(minimumDistance: 14)
            .updating($isTouching) { _, touching, _ in touching = true }
            .onChanged { value in
                if !deck.isHeld {
                    guard abs(value.translation.width) > abs(value.translation.height) else { return }
                    deck.grab(at: value.translation.width)
                }
                deck.pull(to: value.translation.width, width: size)
            }
            .onEnded { value in if deck.isHeld { deck.end(moved: value.translation, velocity: value.velocity.width, width: size) } }
    }

    /// 停下来一会儿再取两边的封面，连续切歌时不白下
    private func preload() async {
        try? await Task.sleep(for: .seconds(1.5))
        for distance in [1, -1] {
            guard !Task.isCancelled, let cover = near[distance]?.coverUrl else { continue }
            _ = await ImagePipeline.shared.image(cover, pixels: 1080)
        }
    }
}

/// 手机横过来时封面只有一百来点，歌名就在右边。滑动时两边的封面只在这一格里进出，不钻到歌名后面去
private struct CoverWindow: ViewModifier {
    let isOn: Bool

    @ViewBuilder
    func body(content: Content) -> some View {
        if isOn { content.clipShape(.rect(cornerRadius: 14, style: .continuous)) } else { content }
    }
}

/// 滑动时旁边的封面最多露到这么远
private struct CoverMargin: ViewModifier {
    let width: CGFloat?

    @ViewBuilder
    func body(content: Content) -> some View {
        if let width { content.clipShape(Rectangle().inset(by: -width)) } else { content }
    }
}

/// 封面上的点和双击。有模组要双击时，点一下要等到确定不是双击才算数
private struct CoverTaps: ViewModifier {
    let waits: Bool
    let tap: () -> Void
    let double: () -> Void

    @ViewBuilder
    func body(content: Content) -> some View {
        if waits {
            content.gesture(TapGesture(count: 2).onEnded(double).exclusively(before: TapGesture().onEnded(tap)))
        } else {
            content.onTapGesture(perform: tap)
        }
    }
}

/// 一张大封面。原地换歌时新旧两张交叉淡化
struct ArtworkView: View {
    let size: CGFloat
    var cornerRadius: CGFloat = 14
    var song: Song?
    var isCurrent = true
    var fades = true
    @Environment(AppModel.self) private var app
    @State private var picture = Fetched<UIImage>()

    /// 歌词和队列上面那张小封面不画模组的特效。手机横过来时大封面也只有一百来点，最小 64
    static func takesLayer(_ size: CGFloat) -> Bool { size >= 64 }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        let cover = (song ?? app.player.song)?.coverUrl
        let ready = picture.value(for: cover, ready: { ImagePipeline.shared.cached($0, pixels: 1080) }) { await ImagePipeline.shared.image($0, pixels: 1080) }
        // 原地换歌时留着上一张，等新的到了再换
        let image = ready ?? (isCurrent && fades && cover != nil ? app.player.artwork : nil)
        ZStack {
            shape.fill(.white.opacity(0.08))
            if let image {
                Image(uiImage: image).resizable().aspectRatio(contentMode: .fill).id(ObjectIdentifier(image)).transition(.opacity)
            } else {
                Image(systemName: (song ?? app.player.song)?.symbol ?? "music.note").font(.system(size: size * 0.28, weight: .medium)).foregroundStyle(.white.opacity(0.35))
            }
        }
        .animation(fades ? .smooth(duration: 0.5) : nil, value: image)
        .overlay {
            if isCurrent, let layer = app.mods.scene.cover, let image, Self.takesLayer(size) {
                ModPicture(layer: layer, patience: ModPicture.coverPatience, shortSide: 1080, cover: image).id(layer.key)
            }
        }
        .frame(width: size, height: size)
        .clipShape(shape)
    }
}
