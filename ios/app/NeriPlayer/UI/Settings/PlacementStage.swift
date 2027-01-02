import SwiftUI

/// 从头顶往下看：人坐在中间，乐器围着他。绕着人转是方向，离得近就响，左右两边一起动。
/// 同样的事下面的滑块都能做，所以这张图不念给旁白听
struct PlacementStage: View {
    @Binding var taste: SpatialTaste
    /// 左右原样铺开，没有拆成乐器
    let isWhole: Bool
    let isEnabled: Bool

    private static let token: CGFloat = 54
    /// 手指松开，或者被系统打断，都会自己清空
    @GestureState private var held: Held?
    @State private var last: StagePart?

    /// 正按着的声音，和手指把它带到了哪里
    private struct Held: Equatable {
        let part: StagePart
        let start: StageSpot
        var spot: StageSpot
        /// 只是碰一下的不能动它，不然存着的会被吸到别处去
        var hasMoved = false

        /// 松手就停在这里
        var place: StageSpot { hasMoved ? part.settled(spot) : start }
    }

    var body: some View {
        VStack(spacing: 8) {
            GeometryReader { frame in
                let reach = (frame.size.width - Self.token) / 2
                ZStack {
                    Listener(reach: reach)
                    edges
                    Group {
                        if isWhole {
                            ForEach([-1, 1], id: \.self) { side in
                                token(side < 0 ? "左" : "右", .drums).modifier(Placed(angle: 30, distance: StagePart.drums.home, side: side, reach: reach))
                            }
                        } else {
                            ForEach(StagePart.allCases) { part in
                                ForEach(part.turns ? [-1, 1] : [1], id: \.self) { movable(part, side: $0, reach: reach) }
                            }
                        }
                    }
                    .transition(.opacity)
                }
                .frame(width: frame.size.width, height: frame.size.height)
            }
            .aspectRatio(1, contentMode: .fit)
            .frame(maxWidth: 340)
            .opacity(isEnabled || isWhole ? 1 : 0.4)
            if !isWhole {
                words.font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center).contentTransition(.numericText())
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 6)
        .animation(Motion.gentle, value: isWhole)
        .onChange(of: held) { _, now in
            guard let now else { return }
            last = now.part
            if now.hasMoved { now.part.put(now.place, in: &taste) }
        }
        // 吸到平常那么响的时候轻轻一下，不看也知道
        .haptic(.selection, trigger: held.map { $0.place.level == 0 }) { $0 == false && $1 == true }
        .accessibilityHidden(true)
    }

    private func movable(_ part: StagePart, side: Int, reach: CGFloat) -> some View {
        let isHeld = held?.part == part, spot = isHeld ? held?.spot ?? part.spot(in: taste) : part.spot(in: taste)
        let range = SpatialTaste.strengths
        let size = 0.86 + CGFloat((spot.level - range.lowerBound) / (range.upperBound - range.lowerBound)) * 0.28
        return token(part.title, part)
            .scaleEffect(size * (isHeld ? 1.1 : 1))
            .modifier(Placed(angle: spot.angle, distance: part.distance(at: spot.level), side: side, reach: reach))
            // 跟着手指时不能慢半拍；松手、拨滑块、换耳机时才滑过去
            .animation(isHeld ? nil : Motion.gentle, value: spot)
            .highPriorityGesture(drag(part, side: side, reach: reach), isEnabled: isEnabled)
    }

    /// 按下去就跟着手指，不用先拖出一段才动，也不会带着整页滚动
    private func drag(_ part: StagePart, side: Int, reach: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 0, coordinateSpace: .global).updating($held) { touch, held, _ in
            let start = held?.start ?? part.spot(in: taste)
            let turned = start.angle * .pi / 180, far = part.distance(at: start.level)
            // 拖过了正前方就停在那里，不会跳到对面去
            let x = max(0, sin(turned) * far + Float(touch.translation.width / reach) * Float(side)), y = -cos(turned) * far + Float(touch.translation.height / reach)
            let hasMoved = held?.hasMoved == true || touch.translation != .zero
            held = Held(part: part, start: start, spot: hasMoved ? part.spot(x: x, y: y) : start, hasMoved: hasMoved)
        }
    }

    private func token(_ title: LocalizedStringKey, _ part: StagePart) -> some View {
        Text(title)
            .font(.caption.weight(.medium))
            .lineLimit(2)
            .minimumScaleFactor(0.6)
            .multilineTextAlignment(.center)
            .padding(4)
            .frame(width: Self.token, height: Self.token)
            .modifier(TokenLook(part: part))
            .contentShape(.circle)
    }

    private var edges: some View {
        VStack {
            Text("前面")
            Spacer()
            Text("身后")
        }
        .font(.caption2)
        .foregroundStyle(.secondary)
    }

    private var words: Text {
        guard let part = held?.part ?? last else { return Text("拖动换方向，拉近更响") }
        let spot = held?.place ?? part.spot(in: taste), level = Text(verbatim: SoundFormat.decibels(spot.level))
        guard let side = part.side(of: spot) else { return Text("\(Text(part.title)) · \(level)") }
        return Text("\(Text(part.title)) · \(Text(side.title)) · \(level)")
    }
}

/// 绕着中心转，换位置时沿着圈走，不从人身上穿过去
private struct Placed: ViewModifier, Animatable {
    var angle: Float
    var distance: Float
    let side: Int
    let reach: CGFloat

    nonisolated var animatableData: AnimatablePair<Float, Float> {
        get { .init(angle, distance) }
        set { (angle, distance) = (newValue.first, newValue.second) }
    }

    func body(content: Content) -> some View {
        let turned = Double(angle) * .pi / 180, far = Double(distance) * reach
        content.offset(x: Double(side) * sin(turned) * far, y: -cos(turned) * far)
    }
}

private struct TokenLook: ViewModifier {
    let part: StagePart
    @Environment(\.onAccent) private var onAccent

    func body(content: Content) -> some View {
        switch part {
        case .voice: content.foregroundStyle(onAccent).background(.tint, in: .circle)
        case .others: content.background(.tint.opacity(0.32), in: .circle)
        case .drums: content.background(Color(.systemGray3), in: .circle)
        case .bass: content.background(Color(.systemGray5), in: .circle)
        }
    }
}

/// 戴着耳机的人，鼻子朝前
private struct Listener: View {
    let reach: CGFloat

    var body: some View {
        Canvas { context, size in
            let middle = CGPoint(x: size.width / 2, y: size.height / 2), unit = reach / 160
            func box(_ x: CGFloat, _ y: CGFloat, _ width: CGFloat, _ height: CGFloat) -> CGRect {
                CGRect(x: middle.x + x * unit, y: middle.y + y * unit, width: width * unit, height: height * unit)
            }
            for ring in [0.38, 0.74, 1] {
                let far = reach * ring
                context.stroke(Path(ellipseIn: CGRect(x: middle.x - far, y: middle.y - far, width: far * 2, height: far * 2)), with: .color(Color(.separator)))
            }
            let body = GraphicsContext.Shading.color(Color(.systemGray)), cans = GraphicsContext.Shading.color(Color(.label))
            context.fill(Path(ellipseIn: box(-33, -3, 66, 28)), with: .color(Color(.systemGray).opacity(0.35)))
            context.fill(Path { nose in
                nose.move(to: box(-7, -14, 0, 0).origin)
                nose.addLine(to: box(0, -26, 0, 0).origin)
                nose.addLine(to: box(7, -14, 0, 0).origin)
                nose.closeSubpath()
            }, with: body)
            context.fill(Path(ellipseIn: box(-17, -17, 34, 34)), with: body)
            context.stroke(
                Path { $0.addArc(center: middle, radius: 18 * unit, startAngle: .degrees(180), endAngle: .degrees(0), clockwise: false) },
                with: cans, style: StrokeStyle(lineWidth: 4 * unit, lineCap: .round)
            )
            for ear in [-21.5, 14.5] as [CGFloat] { context.fill(Path(roundedRect: box(ear, -8, 7, 16), cornerRadius: 3.5 * unit), with: cans) }
        }
    }
}

private extension StagePart {
    var title: LocalizedStringKey {
        switch self {
        case .voice: "人声"
        case .drums: "鼓"
        case .bass: "贝斯"
        case .others: "乐器"
        }
    }
}

private extension StagePart.Side {
    var title: LocalizedStringKey {
        switch self {
        case .front: "前面"
        case .sides: "两侧"
        case .behind: "身后"
        }
    }
}
