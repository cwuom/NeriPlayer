import SwiftUI

/// 欢迎页上最值得先看到的几件事，每件都是会动的小样，颜色取自三张示例封面
struct Highlights: View {
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        // 字放得很大时一格一行，不挤
        let pair = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 12)) : AnyLayout(HStackLayout(spacing: 12))
        VStack(spacing: 12) {
            HighlightTile("普通歌词，也能逐字亮", "手机自己听一遍就能对上，歌不会上传。", color: 0x4A2139) { isShown in
                HStack(spacing: 14) {
                    SampleCover.dusk.view(side: 60)
                    SweepDemo(isWordByWord: true, isRunning: isShown, alignment: .leading)
                }
            }
            pair {
                HighlightTile("关掉人声，跟着唱", "哪首都能变成伴奏。", color: 0xA8433F) { VocalDemo(isRunning: $0) }
                HighlightTile("和朋友一起听", "谁切歌，大家一起换。", color: 0x1F645D) { TogetherDemo(isRunning: $0) }
            }
            .fixedSize(horizontal: false, vertical: true)
            HighlightTile("进度条看得见情绪", "颜色是这首歌的心情，鼓起来的地方是高潮，点一下就跳过去。", color: 0x172E63) { MoodDemo(isRunning: $0) }
            pair {
                HighlightTile("放不了，自动换源", "改放别处的同一首。", color: 0xF3D9B1, ink: 0x36192F) { SourceDemo(isRunning: $0) }
                HighlightTile("换设备也接得上", "歌单和收藏都还在。", color: 0xB4DBDB, ink: 0x12403F) { SyncDemo(isRunning: $0) }
            }
            .fixedSize(horizontal: false, vertical: true)
        }
    }
}

private struct HighlightTile<Demo: View>: View {
    let title: LocalizedStringKey
    let detail: LocalizedStringKey
    let color: Color
    /// 浅色的格子用深色字
    let ink: Color?
    @ViewBuilder let demo: (_ isRunning: Bool) -> Demo
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isShown = true

    init(_ title: LocalizedStringKey, _ detail: LocalizedStringKey, color: UInt32, ink: UInt32? = nil, @ViewBuilder demo: @escaping (Bool) -> Demo) {
        (self.title, self.detail, self.color, self.ink, self.demo) = (title, detail, Color(hex: color), ink.map { Color(hex: $0) }, demo)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            // 小样统一一样高，左右两格的标题才在一条线上
            demo(isShown && !reduceMotion).frame(maxWidth: .infinity, minHeight: 72, alignment: .leading)
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.headline)
                Text(detail).font(.footnote).opacity(0.78)
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .foregroundStyle(ink ?? .white)
        .tint(ink ?? .white)
        .environment(\.colorScheme, ink == nil ? .dark : .light)
        .padding(16)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(color, in: .rect(cornerRadius: 24, style: .continuous))
        // 滑出去就不再画
        .onScrollVisibilityChange(threshold: 0.05) { isShown = $0 }
        .accessibilityElement(children: .combine)
    }
}

// MARK: 会动的小样

/// 三张自己画的示例封面
enum SampleCover: String, CaseIterable {
    case night = "SampleNight", dusk = "SampleDusk", clear = "SampleClear"

    func view(side: CGFloat) -> some View {
        Image(rawValue).resizable().scaledToFit().frame(width: side, height: side).clipShape(.rect(cornerRadius: side * 0.16, style: .continuous)).accessibilityHidden(true)
    }
}

/// 两台设备放着同一首，左边按了下一首，两边一起换
private struct TogetherDemo: View {
    let isRunning: Bool
    private static let seconds = 2.6

    var body: some View {
        Ticking(every: 0.25, isRunning: isRunning) { date in
            let turn = Int(date.timeIntervalSinceReferenceDate / Self.seconds)
            HStack(spacing: 10) {
                device(turn)
                Image(systemName: "forward.fill").font(.callout).symbolEffect(.bounce, value: turn)
                device(turn)
            }
        }
        .frame(maxWidth: .infinity)
        .accessibilityHidden(true)
    }

    private func device(_ turn: Int) -> some View {
        VStack(spacing: 5) {
            ZStack {
                SampleCover.allCases[turn % SampleCover.allCases.count].view(side: 38)
                    .id(turn)
                    .transition(.asymmetric(insertion: .move(edge: .trailing), removal: .move(edge: .leading)).combined(with: .opacity))
            }
            .frame(width: 38, height: 38)
            .clipShape(.rect(cornerRadius: 6, style: .continuous))
            Capsule().fill(.white.opacity(0.85)).frame(width: 26, height: 3)
            Capsule().fill(.white.opacity(0.4)).frame(width: 16, height: 3)
        }
        .padding(6)
        .padding(.bottom, 3)
        .overlay { RoundedRectangle(cornerRadius: 11, style: .continuous).strokeBorder(.white.opacity(0.75), lineWidth: 1.5) }
        .animation(isRunning ? Motion.cover : nil, value: turn)
    }
}

/// 真的进度条：走到高潮时起伏，点隆起的地方就跳过去
private struct MoodDemo: View {
    let isRunning: Bool
    @State private var began = Date.now
    @State private var width: CGFloat = 1
    @State private var jumps = 0
    /// 不自己走的时候停在哪里
    @State private var still = 0.5
    private static let seconds = 16.0

    var body: some View {
        HStack(spacing: 14) {
            SampleCover.night.view(side: 60)
            Ticking(every: 1.0 / 30, isRunning: isRunning) { date in
                let part = isRunning ? fraction(date) : still
                VStack(spacing: 6) {
                    SampleTrack(fraction: part, isPlaying: isRunning)
                        .frame(height: 24)
                        .contentShape(.rect.inset(by: -12))
                        // 两头外面一点也点得到，算作开头和结尾
                        .onTapGesture { jump(to: min(max(0, $0.x / max(1, width)), 1)) }
                        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
                    HStack {
                        Text(verbatim: clock(Int64(part * 214_000)))
                        Spacer()
                        Text(verbatim: "3:34")
                    }
                    .font(.caption.monospacedDigit().weight(.medium)).opacity(0.6)
                }
            }
        }
        .haptic(.selection, trigger: jumps)
        .accessibilityHidden(true)
    }

    private func fraction(_ date: Date) -> Double { max(0, date.timeIntervalSince(began)).truncatingRemainder(dividingBy: Self.seconds) / Self.seconds }

    private func jump(to tapped: Double) {
        let target = ChorusSwell.sample.target(of: tapped, playing: isRunning ? fraction(.now) : still)
        // 点在最末尾时先停在右边一小会儿，不然马上又从头开始，看着像跳错了地方
        if isRunning { began = .now.addingTimeInterval(-min(target, 0.97) * Self.seconds) } else { still = target }
        jumps += 1
    }
}

/// 一首歌原来的平台放不了，过一会儿换成别处的接着放
private struct SourceDemo: View {
    let isRunning: Bool
    private static let seconds = 4.4

    var body: some View {
        Ticking(every: 0.2, isRunning: isRunning) { date in
            let part = date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: Self.seconds) / Self.seconds
            let isFound = !isRunning || part > 0.34
            VStack(alignment: .leading, spacing: 9) {
                HStack(spacing: 10) {
                    SampleCover.clear.view(side: 40).saturation(isFound ? 1 : 0).opacity(isFound ? 1 : 0.55)
                    VStack(alignment: .leading, spacing: 5) {
                        Capsule().frame(width: 54, height: 5)
                        Capsule().frame(width: 34, height: 5).opacity(0.4)
                    }
                    .opacity(isFound ? 1 : 0.45)
                }
                HStack(spacing: 5) {
                    Image(systemName: isFound ? "checkmark.circle.fill" : "exclamationmark.circle.fill").contentTransition(.symbolEffect(.replace))
                    Text(isFound ? "换个来源，接着放" : "这里放不了").contentTransition(.opacity)
                }
                .font(.caption.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.7)
            }
            .animation(Motion.gentle, value: isFound)
        }
        .accessibilityHidden(true)
    }
}

/// 手机上点了喜欢，电脑上也亮起来
private struct SyncDemo: View {
    let isRunning: Bool
    private static let seconds = 3.6

    var body: some View {
        Ticking(isRunning: isRunning) { date in
            let part = isRunning ? date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: Self.seconds) / Self.seconds : 1
            let trip = smooth((part - 0.2) / 0.35), arrived = part >= 0.55
            HStack(spacing: 0) {
                screen("iphone", isLiked: part > 0.12, size: 46)
                GeometryReader { proxy in
                    HStack(spacing: 5) { ForEach(0..<4, id: \.self) { _ in Circle().frame(width: 3, height: 3).opacity(0.35) } }.frame(maxWidth: .infinity, maxHeight: .infinity)
                    Image(systemName: "heart.fill").font(.footnote).foregroundStyle(Self.heart)
                        .position(x: proxy.size.width * trip, y: proxy.size.height / 2 - sin(trip * .pi) * 14)
                        .opacity(trip > 0 && !arrived ? 1 : 0)
                }
                screen("laptopcomputer", isLiked: arrived, size: 46)
            }
            .frame(maxHeight: .infinity)
        }
        .accessibilityHidden(true)
    }

    private static let heart = Color(hex: 0xD64C45)

    private func screen(_ symbol: String, isLiked: Bool, size: CGFloat) -> some View {
        Image(systemName: symbol).font(.system(size: size, weight: .light))
            .overlay { Image(systemName: "heart.fill").font(.system(size: 13)).foregroundStyle(Self.heart).scaleEffect(isLiked ? 1 : 0.2).opacity(isLiked ? 1 : 0).offset(y: symbol == "iphone" ? 0 : -4) }
            .animation(Motion.snappy, value: isLiked)
    }
}

// MARK: 示例进度条

/// 和播放页同一根进度条，换成示例歌的高潮和情绪
struct SampleTrack: View {
    let fraction: Double
    let isPlaying: Bool

    var body: some View {
        SeekTrack(fraction: fraction, swell: .sample, anchor: PlayerSample.background.palette.fields[1], isDragging: false, isPlaying: isPlaying, isWaiting: false, song: nil)
    }
}

extension ChorusSwell {
    static let sample = ChorusSwell(
        main: .init(start: 0.42, end: 0.7, peak: 0.52), others: [.init(start: 0.14, end: 0.27, peak: 0.19, prominence: 0.5)], shape: .surge, moods: [.romantic, .dreamy, .happy]
    )

    private init(main: Mark, others: [Mark], shape: SwellShape, moods: [Mood]) { (self.main, self.others, self.shape, self.moods) = (main, others, shape, moods) }
}
