import SwiftUI

/// 全局只用这几条曲线，手感才统一
enum Motion {
    /// 按钮、开关、角标
    static let snappy = Animation.snappy(duration: 0.28)
    /// 内容出现、消失
    static let gentle = Animation.smooth(duration: 0.42)
    /// 封面和面板这类大块元素
    static let cover = Animation.spring(duration: 0.55, bounce: 0.2)
    /// 歌词滚动
    static let lyric = Animation.spring(duration: 0.7, bounce: 0.1)
}

/// 按下时微微缩小，松手弹回
struct PressableStyle: ButtonStyle {
    var scale: CGFloat = 0.9
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed && !reduceMotion ? scale : 1)
            .opacity(configuration.isPressed ? 0.65 : 1)
            .animation(configuration.isPressed ? .easeOut(duration: 0.12) : .spring(duration: 0.4, bounce: 0.35), value: configuration.isPressed)
    }
}

extension ButtonStyle where Self == PressableStyle {
    static var pressable: PressableStyle { PressableStyle() }
    static func pressable(_ scale: CGFloat) -> PressableStyle { PressableStyle(scale: scale) }
}

extension View {
    /// 新系统用液态玻璃，旧系统退回半透明材质
    @ViewBuilder
    func glassSurface(in shape: some Shape = Capsule(), tint: Color? = nil) -> some View {
        if #available(iOS 26, *) {
            glassEffect(.regular.tint(tint).interactive(), in: shape)
        } else {
            background(.ultraThinMaterial, in: shape)
        }
    }
}

nonisolated func clock(_ ms: Int64) -> String {
    let seconds = max(0, ms) / 1000
    let tail = String(format: "%02d:%02d", seconds / 60 % 60, seconds % 60)
    if seconds >= 3600 { return "\(seconds / 3600):\(tail)" }
    return String(format: "%d:%02d", seconds / 60, seconds % 60)
}

nonisolated func compactCount(_ value: Int64) -> String {
    value.formatted(.number.notation(.compactName).precision(.fractionLength(0...1)))
}

/// 逐帧或定时刷新的内容。锁屏和退到后台时停下，回来接着走
struct Ticking<Content: View>: View {
    var every: Double?
    let isRunning: Bool
    @ViewBuilder let content: (Date) -> Content
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        TimelineView(.animation(minimumInterval: every, paused: !isRunning || scenePhase == .background)) { content($0.date) }
    }
}
