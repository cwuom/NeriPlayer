import NeriCore
import SwiftUI

/// 舞台两种样子各有多大：听的时候要放下一整圈声纹，认出来之后只剩封面。比例和安卓一样
nonisolated struct StageSize: Equatable {
    static let largest: CGFloat = 320
    /// 封面的圆角
    static let corner: CGFloat = 22

    let listening: CGFloat
    var button: CGFloat { listening * 0.39 }
    var cover: CGFloat { listening * 0.72 }
    var found: CGFloat { cover + 18 }

    /// [open] 从 0 到 1；弹过头的那一下会超过 1，封面跟着再大一点
    func side(_ open: Double) -> CGFloat { button + (cover - button) * open }

    func height(_ open: Double) -> CGFloat { listening + (found - listening) * open }

    func corner(_ open: Double) -> CGFloat {
        let shown = min(1, max(0, open))
        return side(open) / 2 * (1 - shown) + Self.corner * shown
    }
}

/// 页面中央的一整块：按钮、声浪和一圈声纹。认出来之后圈散开，按钮长成那首歌的封面
struct SoundStage: View, Animatable {
    let ears: RecognitionModel
    let size: StageSize
    var open: Double
    let action: () -> Void

    /// 收回去的一路上还要画着上一首的封面
    @State private var last: SongGuess?
    @Environment(\.onAccent) private var onAccent

    nonisolated var animatableData: Double {
        get { open }
        set { open = newValue }
    }

    var body: some View {
        let song = (ears.best ?? last)?.song, visible = 1 - open * 1.7
        ZStack {
            // 散开以后就不画了，也不再一帧帧刷新
            if visible > 0 { SoundprintView(ears: ears, spread: 1 + 0.42 * open).opacity(visible) }
            Button(action: action) { core(song) }
                .buttonStyle(.pressable(0.95))
                .accessibilityLabel(label)
        }
        .frame(width: size.listening, height: size.listening)
        .frame(height: size.height(open))
        .onChange(of: ears.best?.song.key, initial: true) { if let best = ears.best { last = best } }
    }

    private func core(_ song: Song?) -> some View {
        let side = size.side(open), shape = RoundedRectangle(cornerRadius: size.corner(open), style: open < 0.5 ? .circular : .continuous)
        return ZStack {
            Rectangle().fill(.tint)
            Image(systemName: ears.state.isRunning ? "stop.fill" : ears.source == .file ? "waveform" : "mic.fill")
                .font(.system(size: size.button * 0.32, weight: .semibold))
                .foregroundStyle(onAccent)
                .contentTransition(.symbolEffect(.replace))
                .opacity(1 - open * 5)
            if let song, open > 0 {
                CoverImage(reference: song.coverUrl, size: size.cover, cornerRadius: 0, symbol: song.symbol)
                    .scaleEffect(side / size.cover)
                    // 图标先走，封面再来，两样不叠在一起
                    .opacity(open * 2.8 - 0.16)
            }
        }
        .frame(width: side, height: side)
        .compositingGroup()
        .clipShape(shape)
        .contentShape(shape)
        .shadow(color: .black.opacity(0.2 * min(1, max(0, open))), radius: 18, y: 8)
    }

    private var label: Text {
        if let best = ears.best { return Text("播放《\(best.song.title)》") }
        if ears.state.isRunning { return Text("停止") }
        return ears.source == .file ? Text("选择音频或视频文件") : Text("点一下开始听")
    }
}

/// 一圈声纹和按钮背后的声浪
private struct SoundprintView: View {
    let ears: RecognitionModel
    let spread: Double

    @State private var clock = SoundprintClock()
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(Router.self) private var router

    private static let directions = (0..<Int(HearingRing.companion.BARS)).map { bar in
        let angle = 2 * Double.pi * Double(bar) / Double(HearingRing.companion.BARS) - .pi / 2
        return CGPoint(x: cos(angle), y: sin(angle))
    }

    var body: some View {
        let isRunning = ears.state.isRunning
        // 没在听时那道光走得很慢，不用每帧都画；开了“减弱动态效果”就停在这一步的样子上，听的时候声纹是内容，照样要画
        let isMoving = (ears.state.step == .listening || !reduceMotion) && !router.showsPlayer
        Ticking(every: isRunning ? nil : 1.0 / 30, isRunning: isMoving) { date in
            let frame = clock.frame(at: date, of: ears.ring, settles: !isMoving)
            Canvas { context, canvas in draw(frame, in: &context, canvas) }
        }
        .accessibilityHidden(true)
    }

    private func draw(_ frame: SoundprintFrame, in context: inout GraphicsContext, _ canvas: CGSize) {
        let half = min(canvas.width, canvas.height) / 2, center = CGPoint(x: canvas.width / 2, y: canvas.height / 2)
        // 像喇叭的纸盆，随声音一鼓一鼓
        for (rest, reach, light) in [(0.24, 0.6, 0.12), (0.12, 0.3, 0.16)] {
            let radius = half * (0.39 + 0.24 * (rest + reach * frame.pulse))
            context.fill(Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: 2 * radius, height: 2 * radius)), with: .style(.tint.opacity(light)))
        }
        let from = half * 0.63 * spread
        for level in frame.levels {
            var path = Path()
            for (bar, height) in level.bars {
                let direction = Self.directions[bar], until = from + max(0.1, half * 0.34 * height)
                path.move(to: CGPoint(x: center.x + direction.x * from, y: center.y + direction.y * from))
                path.addLine(to: CGPoint(x: center.x + direction.x * until, y: center.y + direction.y * until))
            }
            context.stroke(path, with: .style(.tint.opacity(level.light)), style: StrokeStyle(lineWidth: half * 0.021, lineCap: .round))
        }
    }
}

/// 某一刻的一圈
struct SoundprintFrame {
    /// 一样亮的几根一笔画完。逐根画的话，一帧要多提交几十次
    struct Level {
        let light: Double
        var bars: [(bar: Int, height: Double)]
    }

    let pulse: Double
    let levels: [Level]
}

/// 记着上一帧是什么时候，算出这一帧该走多远
final class SoundprintClock {
    private static let shades = 20.0
    private var last: Date?

    func frame(at date: Date, of ring: HearingRing, settles: Bool) -> SoundprintFrame {
        if settles {
            for _ in 0..<40 { ring.advance(seconds: 0.05) }
            last = nil
        } else {
            ring.advance(seconds: Float(last.map { max(0, date.timeIntervalSince($0)) } ?? 0))
            last = date
        }
        let bars = 0..<HearingRing.companion.BARS
        let levels = Dictionary(grouping: bars) { (Double(ring.lightAt(bar: $0)) * Self.shades).rounded() }.map { shade, bars in
            SoundprintFrame.Level(light: shade / Self.shades, bars: bars.map { (Int($0), Double(ring.heightAt(bar: $0))) })
        }
        return SoundprintFrame(pulse: Double(ring.pulse), levels: levels)
    }
}
