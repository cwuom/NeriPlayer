import NeriCore
import SwiftUI

/// 引导里预览用的一首“歌”：封面就是选中的应用图标，歌词取自古诗词，不涉及版权
enum PlayerSample {
    static let artwork = UIImage(named: "Icon\(AppIconChoice.current.rawValue)")
    static let background = PlayerBackground.Sample(palette: artwork?.cgImage.flatMap { CoverPalette($0) } ?? .neutral, artwork: artwork)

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

    /// 每个字平分这一句，句尾留一点停顿
    static func text(_ line: Line) -> Text {
        let word = lineSeconds * 0.82 / Double(line.text.count)
        return line.text.enumerated().reduce(Text(verbatim: "")) { result, item in
            let start = line.start + word * Double(item.offset)
            return Text("\(result)\(Text(verbatim: String(item.element)).customAttribute(WordTime(start: start, end: start + word)))")
        }
    }
}

/// 播放页的缩小版，颜色、按键大小、歌词字号都和真的用同一套设置
struct PlayerPreview: View {
    let showsLyrics: Bool
    @Environment(AppModel.self) private var app
    @Namespace private var shared
    @State private var began = Date.now
    @State private var isPlaying = true

    var body: some View {
        let look = app.settings.look, scale = (showsLyrics ? look.lyricControlSize : look.controlSize).scale
        VStack(spacing: 14) {
            if showsLyrics {
                HStack(spacing: 12) {
                    cover(44)
                    titles(font: .subheadline.weight(.semibold))
                    Spacer(minLength: 0)
                }
                SampleLyrics(began: began, isPlaying: isPlaying).frame(height: 210).transition(.opacity.combined(with: .offset(y: 20)))
            } else {
                cover(148).padding(.top, 6)
                HStack {
                    titles(font: .title3.weight(.semibold))
                    Spacer(minLength: 0)
                    Image(systemName: "heart").font(.title3)
                }
                if app.settings.lyrics.showsOnCover { SampleLine(began: began, isPlaying: isPlaying) }
            }
            VStack(spacing: 6) {
                Ticking(every: 0.1, isRunning: isPlaying) { date in
                    let part = min(1, max(0, position(date) / PlayerSample.duration))
                    Capsule().fill(.white.opacity(0.22)).frame(height: 5).overlay(alignment: .leading) {
                        GeometryReader { proxy in Capsule().fill(.white.opacity(0.9)).frame(width: max(5, proxy.size.width * part)) }
                    }
                }
                HStack(spacing: 0) {
                    small("shuffle", scale)
                    Spacer(minLength: 0)
                    TransportGlyph(symbol: "backward.fill", scale: scale)
                    Spacer(minLength: 0)
                    Button { isPlaying.toggle() } label: {
                        PlayGlyph(isPlaying: isPlaying, isBuffering: false, size: 36 * scale).frame(width: 64 * scale, height: 60 * scale).contentShape(.rect)
                    }
                    .buttonStyle(.pressable(0.84))
                    .accessibilityLabel(isPlaying ? "暂停" : "播放")
                    Spacer(minLength: 0)
                    TransportGlyph(symbol: "forward.fill", scale: scale)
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
        .onChange(of: isPlaying) { _, isPlaying in
            // 暂停时记住放到哪里，接着放时从那里走
            if isPlaying { began = Date.now.addingTimeInterval(-held) } else { held = elapsed(.now) }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("实机预览")
    }

    @State private var held = 0.0

    private func position(_ date: Date) -> Double {
        isPlaying ? elapsed(date) : held
    }

    private func elapsed(_ date: Date) -> Double { date.timeIntervalSince(began).truncatingRemainder(dividingBy: PlayerSample.duration) }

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
        Image(systemName: symbol).font(.system(size: 16 * scale, weight: .semibold)).foregroundStyle(.white.opacity(0.45)).frame(width: 40, height: 44)
    }
}

/// 封面下面正在唱的一句
private struct SampleLine: View {
    let began: Date
    let isPlaying: Bool

    var body: some View {
        Ticking(every: 0.2, isRunning: isPlaying) { date in
            let line = PlayerSample.lines[SampleLyrics.index(at: date, since: began)]
            Text(verbatim: line.text).id(line.id).transition(.blurReplace).frame(maxWidth: .infinity, alignment: .leading)
                .font(.subheadline.weight(.medium)).foregroundStyle(.white.opacity(0.8)).lineLimit(1)
                .animation(Motion.gentle, value: line.id)
        }
        .frame(height: 22)
    }
}

/// 三句歌词跟着时间走，正在唱的逐字亮起来
private struct SampleLyrics: View {
    let began: Date
    let isPlaying: Bool
    @Environment(AppModel.self) private var app

    static func index(at date: Date, since began: Date) -> Int {
        let time = max(0, date.timeIntervalSince(began)).truncatingRemainder(dividingBy: PlayerSample.duration)
        return min(PlayerSample.lines.count - 1, Int(time / PlayerSample.lineSeconds))
    }

    var body: some View {
        let settings = app.settings.lyrics
        Ticking(isRunning: isPlaying) { date in
            let current = Self.index(at: date, since: began)
            let time = max(0, date.timeIntervalSince(began)).truncatingRemainder(dividingBy: PlayerSample.duration)
            VStack(alignment: .leading, spacing: 16) {
                ForEach(PlayerSample.lines.filter { (current...current + 2).contains($0.id) }) { line in
                    let isCurrent = line.id == current
                    VStack(alignment: .leading, spacing: 5) {
                        PlayerSample.text(line).font(.system(size: 27 * settings.scale, weight: .bold))
                            .textRenderer(WordHighlighter(time: isCurrent ? time : -1))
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
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .animation(Motion.lyric, value: current)
        }
        .clipped()
        .accessibilityHidden(true)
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
                Toggle(isOn: .init(get: { settings.playback.findsLocalSource && settings.playback.findsBiliSource }, set: {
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
