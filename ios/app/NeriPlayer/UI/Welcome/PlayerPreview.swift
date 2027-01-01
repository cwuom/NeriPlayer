import NeriCore
import SwiftUI

/// 引导里预览用的一首“歌”：封面是自己画的，歌词取自古诗词，不涉及版权
enum PlayerSample {
    static let artwork = UIImage(named: SampleCover.night.rawValue)
    private static let colors = artwork?.cgImage.flatMap { ColorCut($0) }
    static let background = PlayerBackground.Sample(palette: colors.map { CoverPalette($0) } ?? .neutral, artwork: artwork)
    static let accent = colors.map { CoverAccent.color($0) }

    struct Line: Identifiable {
        let id: Int
        let text: String
        let translation: String
        var start: Double { Double(id) * PlayerSample.lineSeconds }
    }

    static let lineSeconds = 3.4
    static let lines = [
        ("昨夜小楼又东风", "Last night the east wind crossed my tower again"),
        ("恰似一江春水向东流", "Like a river in spring, flowing ever east"),
        ("一声梧叶一声秋", "A rustle of leaves, a note of autumn"),
        ("一点芭蕉一点愁", "A drop on the plantain, a drop of sorrow"),
        ("不如怜取眼前人", "Better to cherish the one before your eyes")
    ].enumerated().map { Line(id: $0.offset, text: $0.element.0, translation: $0.element.1) }

    static var duration: Double { lineSeconds * Double(lines.count) }

    /// 预览放到哪里了。唱完从头再来，时间一直往前走，这样换到第一句时也是接着往上滚
    struct Clock: Equatable {
        private var began = Date.now
        private var held: Double?

        var isPlaying: Bool { held == nil }

        func elapsed(_ date: Date) -> Double { held ?? max(0, date.timeIntervalSince(began)) }

        func position(_ date: Date) -> Double { elapsed(date).truncatingRemainder(dividingBy: PlayerSample.duration) }

        /// 从开始数起的第几句
        func turn(_ date: Date) -> Int { Int(elapsed(date) / PlayerSample.lineSeconds) }

        mutating func toggle() {
            let now = Date.now, reached = elapsed(now)
            if held == nil { held = reached } else { (began, held) = (now.addingTimeInterval(-reached), nil) }
        }
    }

    static func line(_ turn: Int) -> Line { lines[turn % lines.count] }

    /// 每个字平分这一句，句尾留一点停顿
    static func text(_ line: Line) -> Text {
        let word = lineSeconds * 0.82 / Double(line.text.count)
        return line.text.enumerated().reduce(Text(verbatim: "")) { result, item in
            let start = line.start + word * Double(item.offset)
            return Text("\(result)\(Text(verbatim: String(item.element)).customAttribute(WordTime(index: item.offset, start: start, end: start + word)))")
        }
    }
}

/// 播放页的缩小版，颜色、按键大小、歌词字号都和真的用同一套设置
struct PlayerPreview: View {
    let showsLyrics: Bool
    @Environment(AppModel.self) private var app
    @Namespace private var shared
    @State private var clock = PlayerSample.Clock()

    var body: some View {
        let look = app.settings.look, scale = (showsLyrics ? look.lyricControlSize : look.controlSize).scale, isPlaying = clock.isPlaying
        VStack(spacing: 14) {
            if showsLyrics {
                HStack(spacing: 12) {
                    cover(44)
                    titles(font: .subheadline.weight(.semibold))
                    Spacer(minLength: 0)
                }
                SampleLyrics(clock: clock).transition(.opacity.combined(with: .offset(y: 20)))
            } else {
                cover(148).padding(.top, 6)
                HStack {
                    titles(font: .title3.weight(.semibold))
                    Spacer(minLength: 0)
                    Image(systemName: "heart").font(.title3).accessibilityHidden(true)
                }
                if app.settings.lyrics.showsOnCover { SampleLine(clock: clock) }
            }
            VStack(spacing: 6) {
                Ticking(every: 0.1, isRunning: isPlaying) { date in
                    SampleTrack(fraction: clock.position(date) / PlayerSample.duration, isPlaying: isPlaying).frame(height: 18)
                }
                HStack(spacing: 0) {
                    small("shuffle", scale)
                    Spacer(minLength: 0)
                    TransportGlyph(symbol: "backward.fill", scale: scale).accessibilityHidden(true)
                    Spacer(minLength: 0)
                    Button { clock.toggle() } label: {
                        PlayGlyph(isPlaying: isPlaying, isBuffering: false, size: 36 * scale).frame(width: 64 * scale, height: 60 * scale).contentShape(.rect)
                    }
                    .buttonStyle(.pressable(0.84))
                    .accessibilityLabel(isPlaying ? "暂停" : "播放")
                    Spacer(minLength: 0)
                    TransportGlyph(symbol: "forward.fill", scale: scale).accessibilityHidden(true)
                    Spacer(minLength: 0)
                    small("repeat", scale)
                }
            }
        }
        .padding(18)
        .frame(maxWidth: .infinity)
        .foregroundStyle(.white)
        .tint(.white)
        .background { PlayerBackground(sample: PlayerSample.background) }
        .environment(\.colorScheme, .dark)
        .clipShape(.rect(cornerRadius: 30, style: .continuous))
        .shadow(color: .black.opacity(0.18), radius: 18, y: 8)
        .animation(Motion.cover, value: showsLyrics)
        .animation(Motion.cover, value: scale)
        .animation(Motion.gentle, value: app.settings.lyrics)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("实机预览")
    }

    private func cover(_ side: CGFloat) -> some View {
        Image(uiImage: PlayerSample.artwork ?? UIImage()).resizable().scaledToFit()
            .matchedGeometryEffect(id: "cover", in: shared, isSource: true)
            .frame(width: side, height: side)
            .clipShape(.rect(cornerRadius: side * 0.14, style: .continuous))
            .shadow(color: .black.opacity(0.3), radius: side * 0.12, y: side * 0.06)
            .accessibilityHidden(true)
    }

    private func titles(font: Font) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text("夜航").font(font)
            Text(verbatim: "NeriPlayer").font(.footnote).foregroundStyle(.white.opacity(0.62))
        }
        .matchedGeometryEffect(id: "titles", in: shared, properties: .position, anchor: .leading)
    }

    private func small(_ symbol: String, _ scale: CGFloat) -> some View {
        Image(systemName: symbol).font(.system(size: 16 * scale, weight: .semibold)).foregroundStyle(.white.opacity(0.45)).frame(width: 40, height: 44).accessibilityHidden(true)
    }
}

/// 封面下面正在唱的一句
private struct SampleLine: View {
    let clock: PlayerSample.Clock

    var body: some View {
        Ticking(every: 0.2, isRunning: clock.isPlaying) { date in
            let turn = clock.turn(date)
            Text(verbatim: PlayerSample.line(turn).text).id(turn).transition(.blurReplace).frame(maxWidth: .infinity, alignment: .leading)
                .font(.subheadline.weight(.medium)).foregroundStyle(.white.opacity(0.8)).lineLimit(1)
                .animation(Motion.gentle, value: turn)
        }
        .frame(height: 22)
    }
}

/// 几句歌词跟着时间走，正在唱的逐字亮起来。翻译有长有短，窗口的高度不跟着变，放不下的在底下淡出去
private struct SampleLyrics: View {
    let clock: PlayerSample.Clock
    @Environment(AppModel.self) private var app

    var body: some View {
        Color.clear
            .frame(height: 206)
            .overlay(alignment: .topLeading) {
                Ticking(isRunning: clock.isPlaying) { lines(turn: clock.turn($0), time: clock.position($0)) }.padding(.top, 8)
            }
            .mask { EdgeFade(top: 8, bottom: 40) }
            .accessibilityHidden(true)
    }

    private func lines(turn: Int, time: Double) -> some View {
        let settings = app.settings.lyrics
        return VStack(alignment: .leading, spacing: 16 * settings.lineSpacing) {
            ForEach(turn..<turn + 4, id: \.self) { index in
                let line = PlayerSample.line(index), isCurrent = index == turn
                VStack(alignment: .leading, spacing: 5 * settings.lineSpacing) {
                    PlayerSample.text(line).font(.system(size: 27 * settings.scale, weight: .bold))
                        .textRenderer(WordHighlighter(time: isCurrent ? time : -1, riseDuration: 0.7))
                    if settings.showsTranslation {
                        Text(verbatim: line.translation).font(.system(size: 17 * settings.scale * settings.translationScale, weight: .medium)).opacity(0.72)
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
                .opacity(isCurrent ? 1 : 0.6)
                .blur(radius: isCurrent ? 0 : min(1.6, settings.blur * 0.4))
                .transition(.asymmetric(insertion: .opacity, removal: .opacity.combined(with: .move(edge: .top))))
            }
        }
        .animation(Motion.lyric, value: turn)
    }
}

// MARK: 播放页和歌词页

/// 两步共用上面的预览：前一步调按键，后一步调歌词
struct PlayerStep: View {
    let step: WelcomeStep
    @Environment(AppModel.self) private var app

    var body: some View {
        VStack(spacing: 14) {
            PlayerPreview(showsLyrics: step == .lyrics)
            if step == .lyrics { lyrics.transition(.opacity) } else { controls.transition(.opacity) }
        }
    }

    private var controls: some View {
        @Bindable var settings = app.settings
        return VStack(spacing: 14) {
            WelcomeCard(title: "控件大小", detail: "播放页的操作控件会一起按此大小显示") {
                Picker("控件大小", selection: $settings.look.controlSize) { ForEach(PlayerControlSize.allCases) { Text($0.title).tag($0) } }.pickerStyle(.segmented)
            }
            WelcomeCard {
                Toggle("封面下面显示正在唱的一句", isOn: $settings.lyrics.showsOnCover)
                Divider()
                // 设置里是两个开关，只开了一个也算开着
                Toggle(isOn: .init(get: { settings.playback.findsLocalSource || settings.playback.findsBiliSource }, set: {
                    settings.playback.findsLocalSource = $0
                    settings.playback.findsBiliSource = $0
                    app.applyPlayback(reload: false)
                })) { detail("放不了的歌自动换源", "原来的平台放不了时，改放本机或哔哩哔哩上的同一首，播放页会写明换了哪里。") }
                Divider()
                Toggle(isOn: $settings.download.autoFavorites) { detail("自动下载喜欢的音乐", "点了喜欢的歌，连着 Wi‑Fi 时自己存下来。") }
            }
        }
    }

    private var lyrics: some View {
        @Bindable var settings = app.settings
        return VStack(spacing: 14) {
            WelcomeCard {
                VStack(spacing: 6) {
                    LabeledContent("歌词字号") { Text(settings.lyrics.scale, format: .percent.precision(.fractionLength(0))).monospacedDigit() }
                    Slider(value: $settings.lyrics.scale, in: LyricSettings.scales, step: 0.05) { Text("歌词字号") }
                }
                Divider()
                Toggle(isOn: $settings.lyrics.showsTranslation) { detail("显示歌词翻译", "外语歌在原文下面多一行中文。") }
                Divider()
                Toggle(isOn: $settings.lyrics.showsLiveActivity) { detail("锁屏和灵动岛歌词", "不打开应用也能看到正在唱的一句。") }
            }
            WelcomeCard(title: "歌词页控件大小", detail: "如果和封面页不同，页面过渡时控件大小可能不完全一致") {
                Picker("歌词页控件大小", selection: $settings.look.lyricControlSize) { ForEach(PlayerControlSize.allCases) { Text($0.title).tag($0) } }.pickerStyle(.segmented)
            }
        }
    }

    private func detail(_ title: LocalizedStringKey, _ text: LocalizedStringKey) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(title)
            Text(text).font(.footnote).foregroundStyle(.secondary)
        }
    }
}
