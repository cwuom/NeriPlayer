import SwiftUI

/// 进度条：平时很细，按住变粗；拖动按相对位移走，不会一碰就跳。高潮处会隆起来，点一下就从那里开始
struct ProgressBar: View {
    @Environment(AppModel.self) private var app
    @State private var dragging: Double?
    @State private var dragStart: Double = 0
    /// 手指按下时放的是哪首；按着的时候换了歌，这一次拖动就作废
    @State private var dragSong: String?
    @GestureState private var isTouching = false

    var body: some View {
        if app.player.song?.isStation == true { LiveBar() } else { bar }
    }

    @ViewBuilder
    private var bar: some View {
        let player = app.player
        let duration = max(1, Double(player.durationMs))
        let _ = player.seeks
        Ticking(every: 0.25, isRunning: player.isAdvancing && dragging == nil) { _ in
            let position = min(duration, Double(player.positionMs))
            let fraction = dragging ?? position / duration
            let shownMs = Int64(fraction * duration)
            VStack(spacing: 5) {
                GeometryReader { proxy in
                    let swell = ChorusSwell(player.insight, durationMs: player.durationMs)
                    SeekTrack(
                        fraction: player.durationMs > 0 ? fraction : 0, swell: swell, anchor: player.backdrop.palette.fields[1],
                        isDragging: dragging != nil, isPlaying: player.isAdvancing, isWaiting: player.isBuffering, song: player.song?.key
                    )
                    .contentShape(.rect.inset(by: -10))
                    .gesture(drag(width: proxy.size.width, fraction: position / duration, duration: duration))
                    // 点隆起的地方从那一段高潮的开头放；别处不响应，免得误触
                    .onTapGesture { point in
                        let tapped = point.x / max(1, proxy.size.width)
                        guard let target = swell?.target(of: tapped, playing: position / duration), target != tapped else { return }
                        player.seek(to: Int64(target * duration))
                    }
                }
                .frame(height: 18)
                HStack {
                    Text(clock(shownMs))
                    Spacer()
                    Text("-" + clock(Int64(duration) - shownMs))
                }
                .font(.caption.monospacedDigit().weight(.medium))
                .foregroundStyle(.white.opacity(dragging == nil ? 0.55 : 0.95))
                .contentTransition(.identity)
            }
            .animation(Motion.snappy, value: dragging == nil)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("播放进度")
            .accessibilityValue("\(clock(shownMs)) / \(clock(player.durationMs))")
            .accessibilityAdjustableAction { direction in
                let step: Int64 = direction == .increment ? 15_000 : -15_000
                player.seek(to: max(0, player.positionMs + step))
            }
        }
        .haptic(.selection, trigger: dragging == nil)
        .task(id: isTouching) {
            // 手势被系统打断时没有“结束”回调，不收尾进度条就会卡在拖动状态
            guard !isTouching, dragSong != nil else { return }
            try? await Task.sleep(for: .milliseconds(60))
            if !Task.isCancelled { (dragging, dragSong) = (nil, nil) }
        }
        .onChange(of: player.song?.key) { dragging = nil }
        .disabled(player.durationMs <= 0)
    }

    private func drag(width: CGFloat, fraction: Double, duration: Double) -> some Gesture {
        DragGesture(minimumDistance: 1)
            .updating($isTouching) { _, touching, _ in touching = true }
            .onChanged { value in
                if dragSong == nil { (dragStart, dragSong) = (fraction, app.player.song?.key) }
                // 手指只是碰了一下、上下蹭了一下，不算要换地方，不然声音会断一下
                guard dragSong == app.player.song?.key, dragging != nil || abs(value.translation.width) > 3 else { return }
                dragging = min(1, max(0, dragStart + value.translation.width / max(1, width)))
            }
            .onEnded { _ in
                if let target = dragging { app.player.seek(to: Int64(target * duration)) }
                (dragging, dragSong) = (nil, nil)
            }
    }
}

/// 电台没有进度，只告诉人正在直播
private struct LiveBar: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        HStack(spacing: 12) {
            line(fades: .leading)
            Label {
                Text("直播")
            } icon: {
                Image(systemName: "dot.radiowaves.left.and.right").symbolEffect(.variableColor.iterative, isActive: app.player.isAdvancing)
            }
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.white.opacity(0.85))
            .fixedSize()
            line(fades: .trailing)
        }
        // 和进度条一样高，换到电台时下面的按钮不会跳
        .frame(height: 38)
        .accessibilityElement(children: .combine)
    }

    private func line(fades edge: UnitPoint) -> some View {
        LinearGradient(colors: [.clear, .white.opacity(0.3)], startPoint: edge, endPoint: edge == .leading ? .trailing : .leading)
            .frame(height: 3)
            .clipShape(.capsule)
    }
}
