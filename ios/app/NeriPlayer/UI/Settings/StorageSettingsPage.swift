import NeriCore
import SwiftUI

/// 下载和缓存
struct StorageSettingsPage: View {
    @Environment(AppModel.self) private var app
    @State private var cachedBytes: Int64 = 0
    @State private var downloadBytes: Int64 = 0
    /// 打开自动下载时，收藏里还没下的歌
    @State private var existing: [Song]?

    var body: some View {
        @Bindable var settings = app.settings
        Form {
            Section {
                Toggle("和播放音质一样", isOn: $settings.download.followsPlayback)
                if !settings.download.followsPlayback { QualityPickers(quality: $settings.download.quality) }
                ModQualityPickers(place: .download)
            } header: { Text("下载音质") } footer: { if settings.download.followsPlayback { Text("用 Wi‑Fi 下的播放音质。") } }
            Section {
                Toggle("允许用移动网络下载", isOn: $settings.download.overCellular).onChange(of: settings.download.overCellular) { app.downloads.cellularAllowanceChanged() }
                Stepper("同时下载 \(settings.download.parallel) 首", value: $settings.download.parallel, in: 1...DownloadSettings.parallelLimit)
                    .onChange(of: settings.download.parallel) { app.downloads.startNext() }
                Toggle("自动下载喜欢的音乐", isOn: $settings.download.autoFavorites).onChange(of: settings.download.autoFavorites) { _, isOn in if isOn { askExisting() } else { existing = nil } }
            } header: { Text("下载任务") } footer: { Text("新加进“我喜欢的音乐”的歌，连着 Wi‑Fi 时会自己下载。剩余空间不到 32 GB 时停下。") }
            Section {
                NavigationLink { DownloadNamePage().pageBackdrop() } label: { Text("文件名") }
                Toggle("把歌名、歌词和封面写进文件", isOn: $settings.download.writesTags)
                LabeledContent("下载的歌", value: downloadBytes.formatted(.byteCount(style: .file, spellsOutZero: false)))
            } header: { Text("下载的文件") } footer: { Text("文件在“文件”应用的 NeriPlayer 文件夹里，可以拷到别处。") }
            Section {
                Picker("缓存上限", selection: $settings.cacheLimitMegabytes) {
                    ForEach(AppSettings.cacheChoices, id: \.self) { choice in
                        switch choice {
                        case 0: Text("不留").tag(choice)
                        case ..<0: Text("不限制").tag(choice)
                        default: Text(Int64(choice << 20).formatted(.byteCount(style: .memory))).tag(choice)
                        }
                    }
                }
                NavigationLink { CacheCleanupPage().pageBackdrop() } label: {
                    LabeledContent("清理缓存") { Text(cachedBytes.formatted(.byteCount(style: .file, spellsOutZero: false))).monospacedDigit().contentTransition(.numericText()) }
                }
                NavigationLink("存储详情") { StorageDetailsPage().pageBackdrop() }
            } header: { Text("缓存") } footer: { Text("听过的在线歌曲会留在这台设备里，再听时不花流量。超过上限会自动删掉最久没听的。清除缓存不影响下载的歌，也不影响你自己选过或改过的歌词。") }
            .onChange(of: settings.cacheLimitMegabytes) {
                app.cache.setLimit(settings.cacheLimitBytes)
                Task { await measureCache() }
            }
        }
        .animation(Motion.gentle, value: settings.download.followsPlayback)
        .navigationTitle("下载与缓存")
        .navigationBarTitleDisplayMode(.inline)
        .alert("下载已有的歌曲", isPresented: .init(get: { existing != nil }, set: { if !$0 { existing = nil } }), presenting: existing) { songs in
            Button("全部下载") { app.downloads.add(songs, wifiOnly: true) }
            Button("只下载新加入的", role: .cancel) {}
        } message: { songs in Text("“我喜欢的音乐”里还有 \(songs.count) 首没下载，要现在一起下载吗？") }
        .task { await measureCache() }
        // 停在这一页时又下好几首，数字跟着变
        .task(id: [app.downloads.downloadedKeys.count, app.downloads.resizes]) {
            guard let files = try? await app.core.downloads(), !Task.isCancelled else { return }
            downloadBytes = files.reduce(0) { $0 + $1.sizeBytes }
        }
    }

    private func measureCache() async {
        let cached = await CacheKind.total(in: app)
        withAnimation(Motion.gentle) { cachedBytes = cached }
    }

    private func askExisting() {
        app.perform {
            let songs = try await app.core.playlistSongs(id: LocalPlaylist.favoritesId).filter { $0.canDownload && !app.downloads.isDownloaded($0) }
            // 查的时候可能又关掉了
            if !songs.isEmpty, app.settings.download.autoFavorites { existing = songs }
        }
    }
}

/// 下载的文件叫什么名字
private struct DownloadNamePage: View {
    @Environment(AppModel.self) private var app
    @State private var template = ""
    @State private var selection: TextSelection?
    @FocusState private var isEditing: Bool

    private static let titles: [String: LocalizedStringKey] = [
        "%title%": "歌名", "%artist%": "歌手名", "%album%": "专辑名", "%source%": "来源", "%id%": "歌曲编号", "%subAudioId%": "分 P 编号"
    ]

    var body: some View {
        Form {
            Section {
                TextField("文件名模板", text: $template, selection: $selection, axis: .vertical)
                    .font(.body.monospaced())
                    .focused($isEditing)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                ScrollView(.horizontal) {
                    HStack(spacing: 8) {
                        ForEach(app.core.files.placeholders, id: \.self) { item in
                            Button(Self.titles[item] ?? "") { insert(item) }.buttonStyle(.bordered).buttonBorderShape(.capsule).controlSize(.small)
                        }
                    }
                    .padding(.horizontal, 20)
                }
                .scrollIndicators(.hidden)
                .listRowInsets(.init(top: 10, leading: 0, bottom: 10, trailing: 0))
            } footer: { Text("点上面的按钮插到光标位置，或者替换选中的文字。只影响之后下载的歌。") }
            Section("文件名预览") { Text(preview).font(.callout).textSelection(.enabled) }
            Section { Button("恢复默认") { template = app.core.files.defaultTemplate }.disabled(template == app.core.files.defaultTemplate) }
        }
        .navigationTitle("文件名")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { template = app.settings.download.nameTemplate.isEmpty ? app.core.files.defaultTemplate : app.settings.download.nameTemplate }
        .onChange(of: template) { _, value in app.settings.download.nameTemplate = value == app.core.files.defaultTemplate ? "" : value }
    }

    private var preview: String {
        let sample = Song(
            platform: .netease, id: "186016", title: String(localized: "晴天"), artist: String(localized: "周杰伦"), album: String(localized: "叶惠美"),
            durationMs: 269_000, coverUrl: nil, artists: [], albumId: nil, partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
        return app.core.files.fileName(song: sample, template: template, extension: "flac")
    }

    private func insert(_ text: String) {
        if isEditing, case .selection(let range) = selection?.indices, range.upperBound <= template.endIndex {
            template.replaceSubrange(range, with: text)
        } else {
            template += text
        }
    }
}
