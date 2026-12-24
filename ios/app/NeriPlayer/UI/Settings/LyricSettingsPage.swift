import NeriCore
import SwiftUI

/// 设置里的歌词：显示、来源和各家的默认提前量
struct LyricSettingsPage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        Form {
            Section { LyricDisplayControls() } header: { Text("显示") }
            Section {
                Toggle("封面下面显示正在唱的一句", isOn: $settings.lyrics.showsOnCover)
                Toggle(isOn: $settings.lyrics.showsInSystemPlayer) {
                    Text("歌名位置显示歌词")
                    Text("锁屏、控制中心、车机和蓝牙音箱上，歌名会换成正在唱的这一句")
                }
                    .onChange(of: settings.lyrics.showsInSystemPlayer) { app.lyrics.updateSystemPlayer() }
                Toggle(isOn: $settings.lyrics.showsLiveActivity) {
                    Text("锁屏和灵动岛歌词")
                    Text("另外一张卡片，带翻译和下一句")
                }
                    .onChange(of: settings.lyrics.showsLiveActivity) {
                        app.lyrics.updateSystemPlayer()
                        app.surfaces?.updateActivity()
                    }
                Toggle("看歌词时屏幕常亮", isOn: $settings.keepScreenOn)
            }
            Section {
                Picker("优先用哪家", selection: $settings.lyrics.source) {
                    Text("跟着歌曲的平台").tag(String?.none)
                    ForEach(LyricSource.selectable, id: \.name) { Text($0.displayName).tag(String?.some($0.name)) }
                }
                Toggle("优先选逐字的歌词", isOn: $settings.lyrics.prefersWordTimed)
                Toggle("用 AMLL 补逐字歌词", isOn: $settings.lyrics.usesAmll)
            } header: { Text("来源") } footer: { Text("选定的那家没有时，再用歌曲所在平台的。AMLL 收录的是网友一句句对过时间的逐字歌词。") }
            Section {
                Toggle("用哔哩哔哩的视频字幕", isOn: $settings.lyrics.usesSubtitles.animation(Motion.gentle))
                if settings.lyrics.usesSubtitles {
                    Picker("字幕语言", selection: $settings.lyrics.subtitleLanguage) {
                        ForEach(SubtitleLanguage.options, id: \.self) { Text(verbatim: SubtitleLanguage.name($0) ?? $0).tag($0) }
                        if !SubtitleLanguage.options.contains(settings.lyrics.subtitleLanguage) {
                            Text(verbatim: SubtitleLanguage.name(settings.lyrics.subtitleLanguage) ?? settings.lyrics.subtitleLanguage).tag(settings.lyrics.subtitleLanguage)
                        }
                    }
                    Toggle("没有人工字幕时用自动生成的", isOn: $settings.lyrics.usesAiSubtitles)
                }
            } header: { Text("视频字幕") } footer: { Text("要登录哔哩哔哩才能用。") }
            WordAlignSection()
            Section {
                ForEach([LyricSource.netease, .qq, .kugou, .lrclib, .amll, .subtitle], id: \.name) { source in OffsetStepper(source: source) }
            } header: { Text("默认提前显示") } footer: { Text("各家的歌词快慢不一样，这里是整家一起调。单独某一首可以在播放页的歌词选项里调。") }
        }
        .navigationTitle("歌词")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: settings.lyrics.preferences.key) { app.lyrics.preferencesChanged() }
    }
}

private struct OffsetStepper: View {
    let source: LyricSource
    @Environment(AppModel.self) private var app

    var body: some View {
        let value = app.settings.lyrics.offset(source)
        Stepper(value: .init(get: { value }, set: {
            app.settings.lyrics.offsets[source.name] = $0
            app.lyrics.offsetsChanged()
        }), in: -LyricSettings.offsetLimit...LyricSettings.offsetLimit, step: Int(LyricSettings.offsetStep)) {
            LabeledContent(String(localized: source.displayName)) { Text("\(seconds(value)) 秒").monospacedDigit() }
        }
    }
}

private extension LyricPreferences {
    var key: String { "\(source?.name ?? "")|\(prefersWordTimed)|\(usesAmll)|\(usesSubtitles)|\(subtitleLanguage)|\(usesAiSubtitles)" }
}
