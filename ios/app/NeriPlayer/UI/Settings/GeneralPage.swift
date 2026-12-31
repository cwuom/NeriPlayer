import NeriCore
import SwiftUI

struct GeneralPage: View {
    @Environment(AppModel.self) private var app
    @Environment(\.openURL) private var openURL
    @State private var asksReset = false

    var body: some View {
        @Bindable var settings = app.settings
        Form {
            Section {
                Button { openURL(URL(string: UIApplication.openSettingsURLString)!) } label: {
                    LabeledContent {
                        Text(Locale.current.localizedString(forIdentifier: Bundle.main.preferredLocalizations.first ?? "") ?? "")
                    } label: { Text("语言").foregroundStyle(Color.primary) }
                }
            } footer: { Text("在系统设置里给 NeriPlayer 单独选语言，网络权限也在那里。") }
            Section { Picker("打开应用时先看", selection: $settings.look.startPage) { ForEach(StartPage.allCases) { Text($0.title).tag($0) } } }
            Section { Toggle("触感反馈", isOn: $settings.look.usesHaptics) }
            Section { Toggle("记录搜索历史", isOn: $settings.remembersSearches) }
            Section {
                NavigationLink { LogPage().pageBackdrop() } label: { Text("运行日志") }
                Button("重新看一遍欢迎页") { settings.hasOnboarded = false }
            }
            Section {
                Button("重置所有设置项", role: .destructive) { asksReset = true }
                    .confirmationDialog("确认重置所有设置项？", isPresented: $asksReset, titleVisibility: .visible) {
                        Button("重置", role: .destructive) {
                            withAnimation(Motion.gentle) { settings.reset() }
                            app.settingsRestored()
                            app.show("所有设置项已重置")
                        }
                    } message: { Text("歌单、下载、账号和同步连接都会留着。") }
            } footer: { Text("将所有应用设置恢复为默认值，不会清除登录状态和 Cookie。") }
        }
        .navigationTitle("通用")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// 遇到问题时能看、能发给开发者
private struct LogPage: View {
    @State private var lines: [AppLog.Line]?
    @State private var file: URL?
    @State private var crashes: [URL] = []
    @State private var onlyErrors = false

    var body: some View {
        let shown = lines?.filter { !onlyErrors || $0.isError }
        List {
            if !crashes.isEmpty {
                Section("异常退出记录") {
                    ForEach(crashes, id: \.self) { url in
                        ShareLink(item: url) { Label(url.deletingPathExtension().lastPathComponent, systemImage: "ladybug").foregroundStyle(Color.primary) }
                    }
                }
            }
            Section {
                ForEach(shown ?? []) { line in
                    VStack(alignment: .leading, spacing: 3) {
                        HStack {
                            Text(line.date, format: .dateTime.hour().minute().second())
                            Text(line.category)
                            if line.isError { Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange).accessibilityLabel("错误") }
                        }
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(.secondary)
                        Text(line.text).font(.footnote.monospaced()).textSelection(.enabled)
                    }
                }
            } footer: { Text("只记录这次打开应用以后的情况，不含登录信息，也不会自己传出去。") }
        }
        .overlay {
            if shown == nil { ProgressView() } else if shown?.isEmpty == true, crashes.isEmpty {
                ContentUnavailableView(onlyErrors ? "没有错误日志" : "还没有日志", systemImage: "doc.text")
            }
        }
        .navigationTitle("运行日志")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            Toggle("只看错误", systemImage: "line.3.horizontal.decrease", isOn: $onlyErrors)
            if let file { ShareLink(item: file) }
        }
        .task {
            crashes = AppLog.crashes()
            let found = await AppLog.lines()
            lines = found
            file = AppLog.export(found)
        }
    }
}

struct RecommendPage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        Form {
            Section {
                NavigationLink(value: Route.dislikes) {
                    LabeledContent { if !app.dislikes.isEmpty { Text(app.dislikes.count, format: .number) } } label: { Text("不喜欢名单") }
                }
            } footer: { Text("心动模式始终按名单跳过，私人漫游和歌单播放是否跳过由播放设置里的开关决定。") }
            Section {
                Toggle("在进度条上标出高潮", isOn: $settings.insight.marksChorus)
                Toggle("识别歌曲的情绪", isOn: $settings.insight.findsMood)
                Picker("以哪边的结论为准", selection: $settings.insight.prefersAnalysis) {
                    Text("网易云音乐").tag(false)
                    Text("本机分析").tag(true)
                }
                .disabled(!settings.insight.isOn)
                Toggle("充电时分析下载的歌", isOn: $settings.insight.analyzesDownloads).disabled(!settings.insight.isOn)
            } header: { Text("高潮与情绪") } footer: { Text("平时先用网易云音乐的标注，没有的歌由这台设备自己听一遍来判断；选本机分析时不再向平台查询。全程不出声，也不上传。") }
        }
        .navigationTitle("推荐与情绪")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: settings.insight) { app.insightSettingsChanged() }
    }
}

struct AboutPage: View {
    private static let licenses: [(name: String, license: String, link: String)] = [
        ("NeriPlayer", "GPL-3.0", "https://github.com/cwuom/NeriPlayer"),
        ("Kotlin · kotlinx.coroutines · kotlinx.serialization", "Apache-2.0", "https://github.com/Kotlin"),
        ("AndroidX SQLite · Palette", "Apache-2.0", "https://developer.android.com/jetpack/androidx"),
        ("SQLite", "Public Domain", "https://sqlite.org"),
        ("Okio", "Apache-2.0", "https://github.com/square/okio"),
        ("zstd-kmp", "Apache-2.0", "https://github.com/square/zstd-kmp"),
        ("Zstandard", "BSD-3-Clause", "https://github.com/facebook/zstd"),
        ("Accompanist Lyrics", "Apache-2.0", "https://github.com/cwuom/accompanist-lyrics-core"),
        ("AutoEq", "MIT", "https://github.com/jaakkopasanen/AutoEq"),
        ("AMLL TTML Database", "CC0-1.0", "https://github.com/amll-dev/amll-ttml-db"),
        ("LRCLIB", "MIT", "https://lrclib.net")
    ]

    private static let models: [(name: LocalizedStringKey, link: String)] = [
        ("人声分离模型", "https://github.com/cwuom/neri-vocal-separation"),
        ("歌词对齐模型", "https://github.com/cwuom/neri-lyric-alignment")
    ]

    var body: some View {
        Form {
            Section {
                VStack(spacing: 10) {
                    Image("Icon\(AppIconChoice.current.rawValue)").resizable().frame(width: 84, height: 84).clipShape(.rect(cornerRadius: 19, style: .continuous))
                    Text(verbatim: "NeriPlayer").font(.title2.weight(.bold))
                    Text("版本 \(AppVersion.number)（\(AppVersion.build)）").font(.subheadline).foregroundStyle(.secondary).textSelection(.enabled)
                    Text("预览版").font(.footnote.weight(.medium)).foregroundStyle(.tint)
                        .padding(.horizontal, 10).padding(.vertical, 4).background(.tint.opacity(0.12), in: .capsule)
                }
                .frame(maxWidth: .infinity)
                .listRowBackground(Color.clear)
            }
            Section {
                Link("项目主页", destination: URL(string: "https://github.com/cwuom/NeriPlayer")!)
                Link("反馈问题", destination: URL(string: "https://github.com/cwuom/NeriPlayer/issues/new?template=ios-bug-report.yml")!)
                NavigationLink("使用说明与隐私") { StatementPage().pageBackdrop() }
            } footer: { Text("NeriPlayer 不提供也不存储任何音乐，内容来自你登录的平台、你的服务器和你自己的文件。") }
            Section("开源许可") {
                ForEach(Self.licenses, id: \.name) { item in
                    Link(destination: URL(string: item.link)!) { LabeledContent { Text(item.license) } label: { Text(item.name).foregroundStyle(Color.primary) } }
                }
            }
            Section {
                ForEach(Self.models, id: \.link) { item in
                    Link(destination: URL(string: item.link)!) { LabeledContent { Text(verbatim: "CC BY-NC-SA 4.0") } label: { Text(item.name).foregroundStyle(Color.primary) } }
                }
            } footer: { Text("模型只能用于非商业用途，用到时才从项目的发布页下载。") }
        }
        .navigationTitle("关于")
        .navigationBarTitleDisplayMode(.inline)
    }
}
