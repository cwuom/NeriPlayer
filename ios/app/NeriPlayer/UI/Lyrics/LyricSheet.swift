import NeriCore
import SwiftUI

/// 播放页里对着正在放的歌调歌词：提前或推后、显示哪些、换一份、自己改
struct LyricSheet: View {
    enum Page: Hashable { case search(Song), edit(Song) }

    /// 一直跟着正在放的歌；点进“换一份”和“编辑”以后就认定那一首
    @State private var song: Song
    @State private var path: [Page]
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss

    init(song: Song, searches: Bool = false) {
        _song = State(initialValue: song)
        _path = State(initialValue: searches ? [.search(song)] : [])
    }

    var body: some View {
        NavigationStack(path: $path) {
            form
                .navigationTitle(Text(verbatim: song.title))
                .navigationBarTitleDisplayMode(.inline)
                .onChange(of: app.player.song) { _, playing in if let playing { song = playing } }
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
                .navigationDestination(for: Page.self) { page in
                    switch page {
                    case .search(let song): LyricSearchPage(song: song) { path = [] }
                    case .edit(let song): EditLyricsPage(song: song)
                    }
                }
        }
        .presentationDetents([.medium, .large])
    }

    private var form: some View {
        let lyrics = app.lyrics.state.value
        return Form {
            if let lyrics, lyrics.isSynced {
                Section {
                    OffsetRuler(value: .init(get: { app.lyrics.songOffsetMs }, set: { app.lyrics.setSongOffset($0) }))
                        .listRowInsets(.init())
                        .alignmentGuide(.listRowSeparatorLeading) { _ in 20 }
                    CalibrateRow()
                } header: { Text("这首歌的歌词时间") } footer: {
                    let base = app.settings.lyrics.offset(lyrics.source)
                    if base != 0 { Text("另外，\(sourceName(lyrics))的歌词默认提前 \(seconds(base)) 秒，可以在设置里改。") }
                }
            }
            WordAlignSection(showsProgress: true)
            if song.platform == .bilibili { SubtitleSection(song: song) }
            Section {
                LyricDisplayControls(hasTranslation: lyrics?.hasTranslation ?? true, hasRomanized: lyrics?.hasRomanized ?? true)
            }
            Section {
                NavigationLink(value: Page.search(song)) { Label("换一份歌词", systemImage: "text.magnifyingglass") }
                NavigationLink(value: Page.edit(song)) { Label("编辑歌词", systemImage: "square.and.pencil") }
                if let lyrics, !lyrics.lines.isEmpty {
                    Button("分享歌词", systemImage: "square.and.arrow.up") { router.songSheet = SongSheetRequest(kind: .lyricShare(line: nil), song: song) }
                    Button("复制全部歌词", systemImage: "doc.on.doc") {
                        let shows = app.settings.lyrics.showsTranslation
                        copyText(lyrics.lines.map { [$0.text, shows ? $0.translation : nil].compactMap { $0 }.joined(separator: "\n") }.joined(separator: "\n"), app: app)
                    }
                }
            } footer: {
                if let lyrics, !lyrics.lines.isEmpty {
                    if lyrics.isEdited { Text("现在用的是你自己换过或改过的歌词") } else { Text("歌词来自\(sourceName(lyrics))") }
                }
            }
        }
    }

    private func sourceName(_ lyrics: Lyrics) -> String { String(localized: (lyrics.source ?? .file).displayName) }
}

/// 正在放的视频带了哪几种字幕，点一下换过去。选的是语言，以后的视频也先找它
private struct SubtitleSection: View {
    let song: Song
    @Environment(AppModel.self) private var app
    @State private var choices = Loadable<[SubtitleChoice]>.loading

    var body: some View {
        @Bindable var settings = app.settings
        Section {
            Toggle("用视频字幕当歌词", isOn: $settings.lyrics.usesSubtitles.animation(Motion.gentle))
            if settings.lyrics.usesSubtitles {
                switch choices {
                case .loading: ProgressView().frame(maxWidth: .infinity)
                case .failed: Button("没读到字幕，再试一次") { Task { await load() } }
                case .ready(let found) where found.isEmpty: Text(isSignedIn ? "这个视频没有字幕" : "登录哔哩哔哩后才能用视频字幕").foregroundStyle(.secondary)
                case .ready(let found):
                    row(language: "", name: SubtitleLanguage.name("") ?? "", isAi: false)
                    ForEach(found, id: \.language) { row(language: $0.language, name: $0.name, isAi: $0.isAiGenerated) }
                }
            }
        } header: { Text("视频字幕") }
        .task(id: song.key) { await load() }
        .onChange(of: [settings.lyrics.subtitleLanguage, "\(settings.lyrics.usesSubtitles)"]) { app.lyrics.preferencesChanged() }
    }

    private var isSignedIn: Bool { app.accounts.bilibili != nil }

    private func row(language: String, name: String, isAi: Bool) -> some View {
        let isChosen = app.settings.lyrics.subtitleLanguage.caseInsensitiveCompare(language) == .orderedSame
        return Button {
            withAnimation(Motion.snappy) { app.settings.lyrics.subtitleLanguage = language }
        } label: {
            HStack {
                Text(verbatim: name).foregroundStyle(.primary)
                if isAi { Text("自动生成").font(.caption).foregroundStyle(.secondary) }
                Spacer()
                if isChosen { Image(systemName: "checkmark").fontWeight(.semibold).foregroundStyle(.tint) }
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isChosen ? .isSelected : [])
    }

    private func load() async {
        choices = .loading
        do { choices = .ready(try await app.core.lyrics.subtitles(song: song)) } catch { if !error.isCancellation { choices = .failed(error.kind) } }
    }
}

nonisolated func seconds(_ ms: Int64) -> String { (Double(ms) / 1000).formatted(.number.precision(.fractionLength(0...2))) }

/// 设置页和播放页共用的显示选项
struct LyricDisplayControls: View {
    var hasTranslation = true
    var hasRomanized = true
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        if hasTranslation { Toggle("显示翻译", isOn: $settings.lyrics.showsTranslation) }
        if hasRomanized { Toggle("显示音译", isOn: $settings.lyrics.showsRomanized) }
        ScaleSlider(title: "歌词字号", value: $settings.lyrics.scale)
        ScaleSlider(title: "翻译字号", value: $settings.lyrics.translationScale)
        ScaleSlider(title: "歌词行间距", value: $settings.lyrics.lineSpacing, range: LyricSettings.spacings)
        VStack(alignment: .leading, spacing: 6) {
            LabeledContent("远处的歌词变虚") {
                if settings.lyrics.blur == 0 { Text("已关闭") } else { Text(settings.lyrics.blur.formatted(.number.precision(.fractionLength(1)))).monospacedDigit() }
            }
            Slider(value: $settings.lyrics.blur, in: LyricSettings.blurs, step: 0.4) { Text("远处的歌词变虚") }
        }
        .haptic(.selection, trigger: settings.lyrics.blur == LyricSettings().blur) { _, isDefault in isDefault }
    }
}

private struct ScaleSlider: View {
    let title: LocalizedStringKey
    @Binding var value: Double
    var range = LyricSettings.scales

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            LabeledContent(title) { Text(value.formatted(.percent.precision(.fractionLength(0)))).monospacedDigit() }
            Slider(value: $value, in: range, step: 0.05) { Text(title) }
        }
        .haptic(.selection, trigger: value == 1) { _, isDefault in isDefault }
    }
}

/// 横着拖的刻度尺，每格 50 毫秒，往左拖歌词提前
struct OffsetRuler: View {
    @Binding var value: Int64
    @State private var position: Int?
    /// 刻度上面那行数字要的高度
    @ScaledMetric(relativeTo: .caption2) private var numerals = 18.0

    private static let count = Int(LyricSettings.offsetLimit / LyricSettings.offsetStep)
    private static let tick: CGFloat = 11
    private static func tick(of ms: Int64) -> Int { Int((Double(ms) / Double(LyricSettings.offsetStep)).rounded()) }

    var body: some View {
        VStack(spacing: 10) {
            HStack {
                step(-1, "minus")
                Spacer()
                VStack(spacing: 1) {
                    Text(verbatim: seconds(abs(value))).font(.title2.weight(.semibold).monospacedDigit()).contentTransition(.numericText(value: Double(value)))
                    Text(value == 0 ? "没有调整" : value > 0 ? "秒，提前显示" : "秒，推后显示").font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                step(1, "plus")
            }
            .animation(Motion.snappy, value: value)
            .padding(.horizontal, 16)
            ruler
            Button("归零") { select(0) }.font(.subheadline).disabled(value == 0)
        }
        .padding(.vertical, 14)
        .onAppear { position = Self.tick(of: value) }
        // 自动校准以后刻度尺要跟过去；它的结果不一定落在整格上，这时不能反过来改数值
        .onChange(of: value) { _, ms in
            let tick = Self.tick(of: ms)
            if tick != position { withAnimation(Motion.gentle) { position = tick } }
        }
        .onChange(of: position) { _, tick in if let tick, tick != Self.tick(of: value) { value = Int64(tick) * LyricSettings.offsetStep } }
        .haptic(.selection, trigger: position)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("歌词时间")
        .accessibilityValue(Text(value > 0 ? "提前 \(seconds(value)) 秒" : value < 0 ? "推后 \(seconds(-value)) 秒" : "没有调整"))
        .accessibilityAction(named: "归零") { select(0) }
        .accessibilityAdjustableAction { select(value + ($0 == .increment ? 1 : -1) * LyricSettings.offsetStep) }
    }

    private var ruler: some View {
        GeometryReader { proxy in
            ScrollView(.horizontal) {
                LazyHStack(alignment: .bottom, spacing: 0) {
                    ForEach(-Self.count...Self.count, id: \.self) { tick in
                        let isMajor = tick % 10 == 0
                        VStack(spacing: 4) {
                            if tick % 20 == 0 {
                                Text(verbatim: "\(tick / 20)").font(.caption2.monospacedDigit()).foregroundStyle(.secondary).fixedSize()
                            }
                            Capsule().fill(.primary.opacity(isMajor ? 0.5 : 0.2)).frame(width: 2, height: isMajor ? 22 : 13)
                        }
                        .frame(width: Self.tick)
                    }
                }
                .scrollTargetLayout()
            }
            .contentMargins(.horizontal, (proxy.size.width - Self.tick) / 2, for: .scrollContent)
            .scrollPosition(id: $position, anchor: .center)
            .scrollTargetBehavior(.viewAligned(limitBehavior: .never))
            .scrollIndicators(.hidden)
            .overlay(alignment: .bottom) { Capsule().fill(.tint).frame(width: 3, height: 34) }
            .mask { LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.18), .init(color: .black, location: 0.82), .init(color: .clear, location: 1)], startPoint: .leading, endPoint: .trailing) }
        }
        .frame(height: 26 + numerals)
    }

    private func step(_ direction: Int64, _ symbol: String) -> some View {
        Button { select(value + direction * LyricSettings.offsetStep) } label: {
            Image(systemName: symbol).font(.body.weight(.semibold)).frame(width: 40, height: 40).background(.fill.tertiary, in: .circle)
        }
        .buttonStyle(.pressable)
        .buttonRepeatBehavior(.enabled)
    }

    private func select(_ ms: Int64) {
        // 自动校准的结果不在整格上，跟着刻度改会先跳到最近的一格，加一下就成了加一点点，归零也归不到零
        value = min(LyricSettings.offsetLimit, max(-LyricSettings.offsetLimit, ms))
        withAnimation(Motion.snappy) { position = Self.tick(of: value) }
    }
}
