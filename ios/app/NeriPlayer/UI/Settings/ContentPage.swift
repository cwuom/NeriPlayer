import NeriCore
import SwiftUI

/// 优先显示哪些平台，以及向 YouTube 要什么内容
struct ContentPage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        Form {
            Section {
                Picker("使用地区", selection: $settings.content.region) {
                    Text("自动（\(String(localized: ContentSettings.detectedInternational ? "海外" : "中国大陆"))）").tag(ContentSettings.Region.automatic)
                    Text("中国大陆").tag(ContentSettings.Region.mainland)
                    Text("海外").tag(ContentSettings.Region.international)
                }
                NavigationLink { SearchOrderPage().pageBackdrop() } label: { Text("探索来源顺序") }
            } footer: { Text("决定优先显示哪些平台") }
            Section {
                Toggle("启用 YouTube", isOn: $settings.content.usesYouTube)
            } header: { Text(verbatim: "YouTube") } footer: { Text("关闭后隐藏 YouTube 并停止相关请求") }
            if settings.content.usesYouTube {
                // 两样都留空时实际会用什么
                let system = SyncCatalogRules(languageTag: "", countryCode: "", hideExplicit: false, hideMusicVideos: false)
                Section {
                    NavigationLink {
                        PlaceChoices(title: "默认内容语言", codes: ContentSettings.languages, automatic: ContentPage.language(system.language), name: Self.language, selection: $settings.content.youtubeLanguage)
                    } label: { LabeledContent("默认内容语言") { Text(settings.content.youtubeLanguage.isEmpty ? String(localized: "自动") : Self.language(settings.content.youtubeLanguage)) } }
                    NavigationLink {
                        PlaceChoices(title: "默认内容国家或地区", codes: ContentSettings.countries, automatic: ContentPage.country(system.country), name: Self.country, selection: $settings.content.youtubeCountry)
                    } label: { LabeledContent("默认内容国家或地区") { Text(settings.content.youtubeCountry.isEmpty ? String(localized: "自动") : Self.country(settings.content.youtubeCountry)) } }
                    Toggle("隐藏露骨内容", isOn: $settings.content.hidesExplicit)
                    Toggle("隐藏音乐视频", isOn: $settings.content.hidesMusicVideos)
                }
                Section {
                    Picker("YouTube 播放源", selection: $settings.content.youtubePlayer) {
                        Text("自动").tag(ContentSettings.YouTubePlayer.automatic)
                        Text(verbatim: "visionOS").tag(ContentSettings.YouTubePlayer.visionOS)
                        Text(verbatim: "Android VR").tag(ContentSettings.YouTubePlayer.androidVR)
                    }
                } footer: { Text("先用选中的播放源取音频，取不到再换另一个。") }
            }
        }
        .animation(Motion.gentle, value: settings.content.usesYouTube)
        .navigationTitle("内容与发现")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: settings.content) { app.core.content = settings.content.choices }
    }

    static func language(_ tag: String) -> String { Locale.current.localizedString(forIdentifier: tag) ?? tag }
    static func country(_ code: String) -> String { Locale.current.localizedString(forRegionCode: code) ?? code }
}

/// 很长的一列语言或地区，能搜
private struct PlaceChoices: View {
    let title: LocalizedStringKey
    let codes: [String]
    let automatic: String
    let name: (String) -> String
    @Binding var selection: String
    @State private var query = ""
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let places = codes.map { (code: $0, name: name($0)) }
            .filter { query.isEmpty || $0.name.localizedStandardContains(query) || $0.code.localizedStandardContains(query) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        List {
            if query.isEmpty { row("", Text("自动（\(automatic)）")) }
            ForEach(places, id: \.code) { row($0.code, Text(verbatim: $0.name)) }
        }
        .overlay { if places.isEmpty { ContentUnavailableView.search(text: query) } }
        .searchable(text: $query)
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .pageBackdrop()
    }

    private func row(_ code: String, _ label: Text) -> some View {
        Button {
            selection = code
            dismiss()
        } label: {
            HStack {
                label.foregroundStyle(Color.primary)
                Spacer()
                if code == selection { Image(systemName: "checkmark").foregroundStyle(.tint).fontWeight(.semibold) }
            }
            .contentShape(.rect)
        }
        .accessibilityAddTraits(code == selection ? .isSelected : [])
    }
}

/// 搜索里各平台的先后，拖动排序
private struct SearchOrderPage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let shown = app.searchPlatforms, sources = app.mods.sources
        List {
            Section {
                ForEach(shown, id: \.name) { app.title(of: $0) }.onMove { source, target in
                    var next = shown
                    next.move(fromOffsets: source, toOffset: target)
                    app.settings.content.setSearchOrder(next)
                }
            } footer: { Text("拖动调整搜索页里各平台的顺序。") }
            if sources.count > 1 {
                Section {
                    ForEach(sources, id: \.id) { Text(verbatim: $0.title) }.onMove { source, target in
                        var next = sources.map(\.id)
                        next.move(fromOffsets: source, toOffset: target)
                        app.settings.content.setModOrder(next)
                    }
                } header: { Text("模组音源") } footer: { Text("媒体库里也按这个顺序") }
            }
            Section {
                Button("恢复默认") {
                    withAnimation(Motion.gentle) { (app.settings.content.platformOrder, app.settings.content.modOrder) = ([], []) }
                }
                .disabled(app.settings.content.platformOrder.isEmpty && app.settings.content.modOrder.isEmpty)
            }
        }
        .environment(\.editMode, .constant(.active))
        .navigationTitle("探索来源顺序")
        .navigationBarTitleDisplayMode(.inline)
    }
}
