import NeriCore
import SwiftUI

/// 设置里的播放：音质、换源、跳过片段、续播和播放页的样子
struct PlaybackSettingsPage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        Form {
            quality("Wi‑Fi 下的音质", $settings.playback.wifi, .wifi)
            quality("移动网络下的音质", $settings.playback.cellular, .cellular)
            Section {
                Toggle("用本地的歌顶上", isOn: $settings.playback.findsLocalSource)
                Toggle("网易云自动换源", isOn: $settings.playback.findsBiliSource)
            } header: { Text("放不了的歌") } footer: { Text("网易云歌曲没有权限，或者只给试听片段时，先找你导入的同一首，再到哔哩哔哩找。换了音源会在播放页顶上写明。") }
            Section {
                Toggle("自动跳过标注的片段", isOn: $settings.playback.skipsSegments)
            } header: { Text("哔哩哔哩") } footer: { Text("片头、片尾、赞助和非音乐内容由网友在 BilibiliSponsorBlock 标注。查询时只发送视频编号的一小段校验码。") }
            Section {
                Toggle("播放时跳过不喜欢的歌", isOn: $settings.playback.skipsDisliked)
            } footer: { Text("私人漫游不放名单里的歌，歌单播放轮到时跳过。自己点的歌照常播放。") }
            Section {
                Toggle("保留上次播放进度", isOn: $settings.playback.keepsPosition)
                Toggle("保留循环和随机", isOn: $settings.playback.keepsMode)
            } header: { Text("重新打开以后") } footer: { Text("关掉的话，每次打开应用都从这首歌的开头放，或者回到顺序播放。") }
            Section {
                Toggle("记忆长视频播放进度", isOn: $settings.playback.resumesLongItems)
            } footer: { Text("15 分钟以上的内容从上次听到的地方接着放，连了多设备同步时别的设备也能接上。") }
            Section("播放页") {
                NavigationLink("播放页底栏") { PlayerToolsPage().pageBackdrop() }
                Picker("正在播放控件大小", selection: $settings.look.controlSize) { ForEach(PlayerControlSize.allCases) { Text($0.title).tag($0) } }
                Picker("歌词页控件大小", selection: $settings.look.lyricControlSize) { ForEach(PlayerControlSize.allCases) { Text($0.title).tag($0) } }
                Toggle("底部按钮放进悬浮条", isOn: $settings.look.docksTools)
                Toggle("播放页常亮", isOn: $settings.look.keepsPlayerAwake)
                Toggle("滚动显示长歌名", isOn: $settings.look.scrollsTitles)
                Toggle("显示编码和采样率", isOn: $settings.look.showsAudioDetails)
                Toggle("定时到点后播完这首再停", isOn: $settings.playback.sleepFinishesSong)
            }
        }
        .navigationTitle("播放设置")
        .navigationBarTitleDisplayMode(.inline)
        // 音质和换源改了要重新取这一首的地址，其余的不用打断
        .onChange(of: settings.playback) { old, new in
            app.applyPlayback(reload: old.wifi != new.wifi || old.cellular != new.cellular)
        }
    }

    private func quality(_ title: LocalizedStringKey, _ quality: Binding<PlaybackSettings.Quality>, _ place: ModQualityPlace) -> some View {
        Section {
            QualityPickers(quality: quality)
            ModQualityPickers(place: place)
        } header: { Text(title) } footer: { QualityWarning(quality: quality.wrappedValue) }
    }
}

/// 三个平台各选一档音质
struct QualityPickers: View {
    @Binding var quality: PlaybackSettings.Quality
    @Environment(AppModel.self) private var app

    var body: some View {
        ForEach(app.settings.content.streamingPlatforms, id: \.name) { platform in
            QualityPicker(platform: platform, quality: $quality[platform]) { Text(platform.displayName) }
        }
    }
}

/// 一个平台能选的档位，好的在上面
struct QualityPicker<Label: View>: View {
    let platform: Platform
    @Binding var quality: AudioQuality
    @ViewBuilder let label: Label

    var body: some View {
        // 旧版本存的档位这个平台可能没有，按实际会用的那一档打勾
        Picker(selection: Binding { quality.fit(platform: platform) } set: { quality = $0 }) {
            ForEach(AudioQuality.options(for: platform).reversed(), id: \.name) { Text($0.title(on: platform)).tag($0) }
        } label: { label }
    }
}

/// 选中的档位里有要会员或者不一定有的，在下面说明
struct QualityWarning: View {
    let quality: PlaybackSettings.Quality

    var body: some View {
        let lines = [Platform.netease, .bilibili].compactMap { platform in quality[platform].warning(on: platform).map { String(localized: $0) } }
        if !lines.isEmpty { Text(verbatim: lines.joined(separator: "\n")) }
    }
}

/// 把听过的歌记到各个平台
struct ReportingPage: View {
    @Environment(AppModel.self) private var app
    @State private var login: LoginSite?
    @State private var addsServer = false

    var body: some View {
        @Bindable var settings = app.settings
        Form {
            section("同步到网易云音乐", isOn: $settings.playback.reportsNetease, isAvailable: app.accounts.netease?.isExpired == false, isExpired: app.accounts.netease?.isExpired == true,
                    note: "一首歌听满 30 秒或播完后，计入网易云的听歌记录与听歌排行。", missing: missing(app.accounts.netease), action: "登录") { login = .netease }
            section("同步到哔哩哔哩", isOn: $settings.playback.reportsBilibili, isAvailable: app.accounts.bilibili?.isExpired == false, isExpired: app.accounts.bilibili?.isExpired == true,
                    note: "播放视频时上报观看进度，计入哔哩哔哩历史记录；账号暂停了历史记录时不会生效。", missing: missing(app.accounts.bilibili), action: "登录") { login = .bilibili }
            section("同步到音乐服务器", isOn: $settings.playback.reportsServers, isAvailable: !app.accounts.servers.isEmpty,
                    note: "一首歌听满 30 秒或播完后，计入音乐服务器的最近播放与常听排行。", missing: "添加音乐服务器后才能开启", action: "添加") { addsServer = true }
            if !app.accounts.servers.isEmpty { ServerLikesSection() }
            // 登录过期了也要能改回“仅本地”，不然红心一直点不上
            if app.accounts.netease != nil { FavoriteSyncSection() }
            ForEach(app.mods.list, id: \.id) { ModSyncSection(mod: $0, isNamed: true) }
        }
        .navigationTitle("听歌记录传给平台")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: settings.playback) { app.applyPlayback(reload: false) }
        .animation(Motion.gentle, value: app.accounts)
        .sheet(item: $login) { SignInSheet(site: $0) }
        .sheet(isPresented: $addsServer) { ServerLoginView() }
    }

    private func missing(_ account: AccountInfo?) -> LocalizedStringKey { account == nil ? "登录对应平台后才能开启" : "登录已失效，请重新登录" }

    /// 还没登录时开关的位置换成登录，不留一个点不动的开关。登录过期了、原来又开着的还给一个，不用重新登录也能关掉
    private func section(_ title: LocalizedStringKey, isOn: Binding<Bool>, isAvailable: Bool, isExpired: Bool = false, note: LocalizedStringKey, missing: LocalizedStringKey, action: LocalizedStringKey, connect: @escaping () -> Void) -> some View {
        let canTurnOff = isExpired && isOn.wrappedValue
        return Section {
            if isAvailable || canTurnOff { Toggle(title, isOn: isOn) }
            if !isAvailable {
                Button(action: connect) {
                    LabeledContent { Text(action).foregroundStyle(.tint) } label: { Text(canTurnOff ? missing : title).foregroundStyle(Color.primary) }.contentShape(.rect)
                }
            }
        } footer: { Text(isAvailable || canTurnOff ? note : missing) }
    }
}
