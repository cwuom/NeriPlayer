import SwiftUI

/// 方位校准：把声音拖到耳边，再说它在哪边。画面不能透露答案
struct HeadFitPage: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var fit = HeadFitModel()

    var body: some View {
        ScrollView {
            VStack(spacing: 28) {
                HeadFitStage(fit: fit).frame(maxWidth: 320)
                words.frame(maxWidth: .infinity).multilineTextAlignment(.center)
                controls
            }
            .frame(maxWidth: 480)
            .frame(maxWidth: .infinity)
            .padding(24)
        }
        .scrollBounceBehavior(.basedOnSize)
        .animation(Motion.gentle, value: fit.phase)
        .navigationTitle("方位校准")
        .navigationBarTitleDisplayMode(.inline)
        .haptic(.selection, trigger: fit.answers.count)
        .onChange(of: app.spatial.isPlayable) { _, isPlayable in if !isPlayable { fit.lose() } }
        .onChange(of: scenePhase) { _, now in if now == .background { fit.cancel() } }
        .onDisappear { fit.cancel() }
    }

    @ViewBuilder private var words: some View {
        switch fit.phase {
        case .dragging(let round):
            Words(title: "把声音拖到耳边", text: "慢慢往右拖，声音刚到耳朵旁边就停", hint: "第 \(round.number) 次，共 \(HeadFitRounds.count) 次")
        case .done(.fitted(let head)):
            Words(title: "调好了", text: Self.change(head))
        case .done(.unsteady):
            Words(title: "几次差得有点多", text: "先不改，可以再试一次")
        case .done(.reversed):
            Words(title: "左右好像反了", text: "看看两只耳机有没有戴反")
        case .stopped where app.spatial.isPlayable:
            Words(title: "声音中断了", text: "保持耳机连接，再试一次")
        case .ready, .stopped:
            Words(title: app.spatial.isPlayable ? "按你的头，调整两侧声音的位置" : "先连接耳机", text: "戴好两只耳机，大约一分钟")
        }
    }

    private static func change(_ head: Float) -> LocalizedStringKey {
        let percent = Int(((head - 1) * 100).rounded())
        if percent == 0 { return "现在这样正合适" }
        return percent > 0 ? "两侧的声音往外放了 \(percent)%" : "两侧的声音往里收了 \(-percent)%"
    }

    @ViewBuilder private var controls: some View {
        switch fit.phase {
        case .dragging:
            VStack(spacing: 16) {
                Slider(value: .init(get: { fit.place }, set: { fit.drag(to: $0) })) { Text("把声音拖到耳边") }
                Text("声音在哪边？").font(.headline).foregroundStyle(fit.hasMoved ? .primary : .secondary)
                HStack(spacing: 12) {
                    side("左边", isLeft: true)
                    side("右边", isLeft: false)
                }
                .disabled(!fit.hasMoved)
                Button("取消") { fit.cancel() }
            }
        case .done(.fitted):
            VStack(spacing: 16) {
                Button("完成") { dismiss() }.modifier(Main())
                Button("重新校准", action: start).disabled(!app.spatial.isPlayable)
            }
        case .ready:
            Button("戴好了，开始", action: start).modifier(Main()).disabled(!app.spatial.isPlayable)
        case .done, .stopped:
            Button("重试", action: start).modifier(Main()).disabled(!app.spatial.isPlayable)
        }
    }

    private func side(_ title: LocalizedStringKey, isLeft: Bool) -> some View {
        Button {
            if let head = fit.answer(isLeft: isLeft) { app.spatial.set(head: head) }
        } label: { Text(title).frame(maxWidth: .infinity) }
            .modifier(Main())
    }

    private func start() { fit.start { [app] in await app.quiet() } }

    private struct Main: ViewModifier {
        func body(content: Content) -> some View { content.buttonStyle(.borderedProminent).buttonBorderShape(.capsule).controlSize(.large) }
    }

    private struct Words: View {
        let title: LocalizedStringKey
        let text: LocalizedStringKey
        var hint: LocalizedStringKey?

        var body: some View {
            VStack(spacing: 8) {
                Text(title).font(.title2.bold())
                Text(text).foregroundStyle(.secondary)
                if let hint { Text(hint).font(.footnote).foregroundStyle(.secondary).contentTransition(.numericText()) }
            }
            .fixedSize(horizontal: false, vertical: true)
            .transition(.opacity)
        }
    }
}

/// 从头顶往下看的一个人，两边一起冒声波，看不出声音其实在哪边、多靠外。
/// 答了哪边，哪边亮一下；调好以后，两侧的声音从普通的位置挪到新的位置
struct HeadFitStage: View {
    let fit: HeadFitModel
    /// 差 1% 也要看得出来，画的时候放大
    private static let shownBigger = 2.2
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var begun = Date.now

    private var head: Double? { if case .done(.fitted(let head)) = fit.phase { Double(head) } else { nil } }

    var body: some View {
        GeometryReader { frame in
            let half = frame.size.width * 0.2, ear = half * 1.08
            ZStack {
                if fit.isDragging {
                    Ticking(isRunning: !reduceMotion) { now in
                        Canvas { context, size in Self.rings(context, size, half: half, ear: ear, seconds: now.timeIntervalSince(begun)) }
                    }
                    .transition(.opacity)
                }
                ForEach([-1.0, 1], id: \.self) { side in
                    Glow(answers: fit.answers, isLeft: side < 0, size: half * 3.2).offset(x: side * ear)
                    sound(side: side, usual: half * 1.95, size: half * 0.48)
                }
                Person(half: half)
            }
            .frame(width: frame.size.width, height: frame.size.height)
        }
        .aspectRatio(1.15, contentMode: .fit)
        .accessibilityHidden(true)
    }

    /// 虚线是普通大小时的位置，实心的是调好以后的
    private func sound(side: Double, usual: Double, size: Double) -> some View {
        ZStack {
            Circle().strokeBorder(.secondary, style: .init(lineWidth: 1.5, dash: [4, 4])).frame(width: size, height: size).offset(x: side * usual)
            Circle().fill(.tint).frame(width: size * 0.72, height: size * 0.72).offset(x: side * usual * (1 + ((head ?? 1) - 1) * Self.shownBigger))
        }
        .opacity(head == nil ? 0 : 1)
        .animation(head == nil ? nil : Motion.cover, value: head)
    }

    private static func rings(_ context: GraphicsContext, _ size: CGSize, half: Double, ear: Double, seconds: Double) {
        for side in [-1.0, 1] {
            for ring in 0..<3 {
                let out = (seconds / 2.4 + Double(ring) / 3).truncatingRemainder(dividingBy: 1), far = half * (0.3 + 1.2 * out)
                let middle = CGPoint(x: size.width / 2 + side * ear, y: size.height / 2)
                let circle = Path(ellipseIn: CGRect(x: middle.x - far, y: middle.y - far, width: far * 2, height: far * 2))
                context.stroke(circle, with: .style(.tint.opacity(0.42 * (1 - out))), lineWidth: 3 - 2 * out)
            }
        }
    }

    private struct Glow: View {
        let answers: [Bool]
        let isLeft: Bool
        let size: Double

        var body: some View {
            Circle()
                .fill(RadialGradient(colors: [.accentColor.opacity(0.55), .clear], center: .center, startRadius: 0, endRadius: size / 2))
                .frame(width: size, height: size)
                .phaseAnimator([0.0, 1, 0], trigger: answers.count { $0 == isLeft }) { glow, shown in
                    glow.opacity(shown).scaleEffect(0.6 + 0.4 * shown)
                } animation: { $0 == 1 ? .easeOut(duration: 0.18) : .easeIn(duration: 0.6) }
        }
    }

    private struct Person: View {
        let half: Double

        var body: some View {
            let tall = half * 1.2, line = Color(.systemGray2)
            ZStack {
                Path { nose in
                    nose.move(to: CGPoint(x: half * 0.76, y: tall * 0.46))
                    nose.addQuadCurve(to: CGPoint(x: half * 1.24, y: tall * 0.46), control: CGPoint(x: half, y: 0))
                }
                .fill(Color(.systemGray4))
                .frame(width: half * 2, height: tall * 0.5)
                .offset(y: -tall * 1.19)
                ForEach([-1.0, 1], id: \.self) { side in
                    Capsule().fill(.tint).frame(width: half * 0.26, height: tall * 0.46).offset(x: side * half * 1.08)
                }
                Ellipse().fill(Color(.systemGray5)).stroke(line, lineWidth: 1.5).frame(width: half * 2, height: tall * 2)
            }
        }
    }
}
